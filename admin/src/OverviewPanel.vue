<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { ElButton, ElMessage } from "element-plus";
import { authenticated, request, type AdminOverview } from "./api";

export type OverviewTarget =
  | "channels"
  | "subscriptions"
  | "health"
  | "catalogs"
  | "updates"
  | "devices";

interface OverviewIssue {
  id: string;
  level: "danger" | "warn" | "info";
  tag: string;
  title: string;
  detail: string;
  target: OverviewTarget;
  actionLabel: string;
}

const props = defineProps<{
  refreshKey: number;
}>();

const emit = defineEmits<{
  expired: [];
  navigate: [target: OverviewTarget];
}>();

const state = ref<AdminOverview>();
const busy = ref(false);
const errorMessage = ref("");

function formatTime(ts: number | null): string {
  if (!ts) return "尚未检测";
  return new Date(ts * 1000).toLocaleString("zh-CN", {
    hour12: false,
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
  });
}

function updateModeLabel(mode: string): string {
  if (mode === "required") return "强制更新";
  if (mode === "silent") return "静默检查";
  return "推荐更新";
}

function capacityLabel(
  status: AdminOverview["devices"]["capacityStatus"],
): string {
  if (status === "at_limit") return "已达上限";
  if (status === "near_limit") return "接近上限";
  if (status === "normal") return "接入正常";
  return "不限上限";
}

function capacityBadgeClass(
  status: AdminOverview["devices"]["capacityStatus"],
): string {
  if (status === "at_limit") return "danger";
  if (status === "near_limit") return "warn";
  return "ok";
}

const okPercent = computed(() => {
  const src = state.value?.sources;
  if (!src || src.totalLines <= 0) return 0;
  return Math.round((src.okLines / src.totalLines) * 100);
});

const issues = computed<OverviewIssue[]>(() => {
  const data = state.value;
  if (!data) return [];
  const list: OverviewIssue[] = [];

  if (data.devices.atLimit) {
    list.push({
      id: "device-at-limit",
      level: "danger",
      tag: "设备接入",
      title:
        data.devices.limit === 0
          ? "当前已暂停新设备接入（上限为 0）"
          : `设备已达接入上限（${data.devices.total} / ${data.devices.limit} 台）`,
      detail: "新安装的电视将无法登记，如需新增请调高上限。",
      target: "devices",
      actionLabel: "管理设备",
    });
  } else if (data.devices.nearLimit && data.devices.limit !== null) {
    list.push({
      id: "device-near-limit",
      level: "warn",
      tag: "设备接入",
      title: `设备接入接近上限（${data.devices.total} / ${data.devices.limit} 台）`,
      detail: "已登记数量接近配额（禁用设备保留名额），请提前核对。",
      target: "devices",
      actionLabel: "查看设备",
    });
  }

  if (data.devices.disabled > 0) {
    list.push({
      id: "device-disabled",
      level: "warn",
      tag: "设备状态",
      title: `共有 ${data.devices.disabled} 台设备处于禁用状态`,
      detail: "禁用设备将无法获取受限配置，可在设备管理中随时恢复启用。",
      target: "devices",
      actionLabel: "前往设备",
    });
  }

  for (const item of data.sources.recentFailures) {
    const isFamilyOnly = item.familyOnly;
    const statusText = item.degraded
      ? "已自动降级"
      : isFamilyOnly
        ? "服务端不可达（家庭专属）"
        : "探测失败";
    list.push({
      id: `source-${item.lineId}`,
      level: isFamilyOnly ? "info" : item.degraded ? "danger" : "warn",
      tag: "播放源",
      title: `${item.channelName} · ${statusText}`,
      detail: [item.note, item.error].filter(Boolean).join(" · ") || "请检查播放源可用性",
      target: "health",
      actionLabel: "查看线路",
    });
  }

  if (data.sources.unknownLines > 0) {
    list.push({
      id: "source-unknown",
      level: "info",
      tag: "播放源",
      title: `${data.sources.unknownLines} 条线路尚未检测`,
      detail: "未检测线路不计入正常可用，可前往播放源健康检测执行一键探测。",
      target: "health",
      actionLabel: "前往检测",
    });
  }

  for (const sub of data.subscriptions.failedItems) {
    list.push({
      id: `sub-${sub.source}`,
      level: "danger",
      tag: "订阅刷新",
      title: `订阅「${sub.source}」最近刷新失败`,
      detail: sub.error || "请检查订阅来源或网络连接（失败不影响已发布配置）。",
      target: "subscriptions",
      actionLabel: "查看订阅",
    });
  }

  if (data.release.hasUnpublishedChanges) {
    list.push({
      id: "release-unpublished",
      level: "warn",
      tag: "配置发布",
      title: `草稿 v${data.release.draftVersion} 存在未发布修改`,
      detail:
        data.release.revision > 0
          ? `当前公开配置为 v${data.release.revision}，发布后电视刷新配置生效。`
          : "当前尚未发布公开配置，添加频道后请点击发布配置。",
      target: "channels",
      actionLabel: "去发布",
    });
  }

  return list;
});

async function load(showToast = false) {
  if (busy.value) return;
  busy.value = true;
  errorMessage.value = "";
  try {
    state.value = await request<AdminOverview>("overview");
    if (showToast) ElMessage.success("概览数据已刷新");
  } catch (error) {
    if (!authenticated()) emit("expired");
    const msg =
      error instanceof Error && !(error instanceof TypeError)
        ? error.message
        : "无法读取家庭概览";
    errorMessage.value = msg;
    if (showToast) ElMessage.error(msg);
  } finally {
    busy.value = false;
  }
}

onMounted(() => load(false));
watch(
  () => props.refreshKey,
  () => {
    if (authenticated()) load(false);
  },
);
</script>

<template>
  <section id="section-overview" class="overview-panel">
    <header class="overview-head">
      <div>
        <h1>家庭概览</h1>
        <small>
          实时汇总设备接入、播放源探测、订阅片库与发布版本（不含观看记录） ·
          更新于 {{ formatTime(state?.generatedAt ?? null) }}
        </small>
      </div>
      <div class="head-actions">
        <el-button :loading="busy" @click="load(true)">刷新概览</el-button>
      </div>
    </header>

    <p v-if="errorMessage && !state" class="overview-error">
      {{ errorMessage }}
    </p>

    <template v-if="state">
      <p v-if="state.degradedModules.length" class="degraded-banner">
        部分模块暂时不可用（{{
          state.degradedModules.join("、")
        }}），已安全降级显示，不影响其他管理操作。
      </p>

      <div class="stat-cards">
        <button
          type="button"
          class="stat-card"
          @click="emit('navigate', 'devices')"
        >
          <div class="card-top">
            <span class="card-label">家庭设备</span>
            <span
              class="pill"
              :class="capacityBadgeClass(state.devices.capacityStatus)"
            >
              {{ capacityLabel(state.devices.capacityStatus) }}
            </span>
          </div>
          <div class="card-value">
            <strong>{{ state.devices.enabled }}</strong>
            <span>/ {{ state.devices.total }} 台启用</span>
          </div>
          <div class="card-meta">
            <span>已禁用 {{ state.devices.disabled }} 台</span>
            <span
              >上限
              {{
                state.devices.limit === null
                  ? "不限"
                  : state.devices.limit + " 台"
              }}</span
            >
            <span>宽限 {{ state.devices.graceDays }} 天</span>
          </div>
        </button>

        <button
          type="button"
          class="stat-card"
          @click="emit('navigate', 'health')"
        >
          <div class="card-top">
            <span class="card-label">播放源可用</span>
            <span class="pill neutral">服务端探测</span>
          </div>
          <div class="card-value">
            <strong>{{ state.sources.okLines }}</strong>
            <span>/ {{ state.sources.totalLines }} 线正常</span>
          </div>
          <div class="meter" aria-hidden="true">
            <div class="meter-fill" :style="{ width: okPercent + '%' }" />
          </div>
          <div class="card-meta">
            <span>{{ state.sources.totalChannels }} 频道</span>
            <span>未检测 {{ state.sources.unknownLines }}</span>
            <span :class="{ 'text-danger': state.sources.failedLines > 0 }"
              >失败 {{ state.sources.failedLines }}</span
            >
            <span :class="{ 'text-warn': state.sources.degradedLines > 0 }"
              >降级 {{ state.sources.degradedLines }}</span
            >
            <span>专属 {{ state.sources.familyOnlyLines }}</span>
          </div>
        </button>

        <div class="stat-card static-card">
          <div class="card-top">
            <span class="card-label">订阅与片库</span>
            <span
              class="pill"
              :class="state.subscriptions.failed > 0 ? 'danger' : 'ok'"
            >
              {{
                state.subscriptions.failed > 0
                  ? `${state.subscriptions.failed} 订阅异常`
                  : "运行正常"
              }}
            </span>
          </div>
          <div class="dual-metric">
            <button
              type="button"
              class="sub-metric"
              @click="emit('navigate', 'subscriptions')"
            >
              <small>外部订阅</small>
              <strong
                >{{ state.subscriptions.active }} /
                {{ state.subscriptions.configured }}</strong
              >
              <span>启用 / 配置</span>
            </button>
            <button
              type="button"
              class="sub-metric"
              @click="emit('navigate', 'catalogs')"
            >
              <small>点播片库</small>
              <strong
                >{{ state.catalogs.enabled }} /
                {{ state.catalogs.configured }}</strong
              >
              <span>启用 / 配置</span>
            </button>
          </div>
        </div>

        <div class="stat-card static-card">
          <div class="card-top">
            <span class="card-label">配置与版本</span>
            <span
              class="pill"
              :class="state.release.hasUnpublishedChanges ? 'warn' : 'ok'"
            >
              {{
                state.release.hasUnpublishedChanges ? "有未发布修改" : "已同步"
              }}
            </span>
          </div>
          <button
            type="button"
            class="release-link"
            @click="emit('navigate', 'channels')"
          >
            <div class="card-value">
              <strong>{{
                state.release.revision
                  ? "v" + state.release.revision
                  : "未发布"
              }}</strong>
              <span
                >草稿 v{{ state.release.draftVersion }} ·
                {{ state.release.draftChannelCount }} 台</span
              >
            </div>
          </button>
          <button
            type="button"
            class="release-link card-meta release-meta"
            @click="emit('navigate', 'updates')"
          >
            <span v-if="state.release.appUpdate">
              APK {{ state.release.appUpdate.versionName }}（{{
                state.release.appUpdate.versionCode
              }}）· {{ updateModeLabel(state.release.appUpdate.mode) }}
            </span>
            <span v-else>尚未发布 APK 应用更新</span>
          </button>
        </div>
      </div>

      <nav class="quick-links" aria-label="快捷入口">
        <el-button size="small" @click="emit('navigate', 'channels')"
          >直播频道</el-button
        >
        <el-button size="small" @click="emit('navigate', 'subscriptions')"
          >订阅刷新</el-button
        >
        <el-button size="small" @click="emit('navigate', 'health')"
          >播放源检测</el-button
        >
        <el-button size="small" @click="emit('navigate', 'catalogs')"
          >影视源管理</el-button
        >
        <el-button size="small" @click="emit('navigate', 'updates')"
          >应用更新</el-button
        >
        <el-button size="small" @click="emit('navigate', 'devices')"
          >设备管理</el-button
        >
      </nav>

      <div class="issues-box">
        <div class="issues-head">
          <h2>最近异常与待处理摘要</h2>
          <small>
            最近探测：{{ formatTime(state.sources.lastCheckedAt) }}
          </small>
        </div>

        <p v-if="!issues.length" class="all-good">
          当前家庭设备接入、播放源状态、订阅与配置发布均无待处理异常。
        </p>

        <ul v-else class="issue-list">
          <li
            v-for="item in issues"
            :key="item.id"
            class="issue-item"
            :class="item.level"
          >
            <div class="issue-body">
              <div class="issue-title-row">
                <span class="pill" :class="item.level">{{ item.tag }}</span>
                <strong>{{ item.title }}</strong>
              </div>
              <small class="issue-detail">{{ item.detail }}</small>
            </div>
            <el-button
              link
              type="primary"
              class="issue-action"
              @click="emit('navigate', item.target)"
              >{{ item.actionLabel }}</el-button
            >
          </li>
        </ul>

        <p class="probe-note">
          {{ state.sources.probeNotice }} 未检测线路不计入正常统计。
        </p>
      </div>
    </template>
  </section>
</template>

<style scoped>
.overview-panel {
  margin-bottom: 24px;
}
.overview-head {
  margin-bottom: 16px;
}
.head-actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}
.overview-error {
  margin: 0;
  padding: 12px;
  border-radius: 8px;
  background: #fdecec;
  color: #ad2828;
}
.degraded-banner {
  margin: 0 0 14px;
  padding: 10px 12px;
  border-radius: 8px;
  background: #fff3e0;
  color: #8f4f00;
  font-size: 13px;
}
.stat-cards {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}
.stat-card {
  width: 100%;
  text-align: left;
  font: inherit;
  color: inherit;
  background: #f8fafd;
  border: 1px solid #e5ecf6;
  border-radius: 12px;
  padding: 14px;
  display: grid;
  gap: 10px;
  min-width: 0;
  cursor: pointer;
  transition:
    border-color 0.15s ease,
    background-color 0.15s ease;
}
.stat-card:hover {
  border-color: #9ab9e4;
  background: #f2f7fe;
}
.static-card {
  cursor: default;
}
.static-card:hover {
  border-color: #e5ecf6;
  background: #f8fafd;
}
.card-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}
.card-label {
  font-size: 13px;
  font-weight: 600;
  color: #46556e;
}
.card-value {
  display: flex;
  align-items: baseline;
  gap: 6px;
  flex-wrap: wrap;
}
.card-value strong {
  font-size: 24px;
  line-height: 1.15;
  color: #152238;
}
.card-value span {
  font-size: 12px;
  color: #627089;
}
.card-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 10px;
  font-size: 12px;
  color: #5b6982;
  overflow-wrap: anywhere;
}
.release-meta {
  color: #364762;
}
.release-link {
  border: 0;
  background: transparent;
  padding: 0;
  margin: 0;
  text-align: left;
  font: inherit;
  color: inherit;
  cursor: pointer;
}
.release-link:hover {
  color: #1f4f94;
}
.meter {
  height: 6px;
  border-radius: 999px;
  background: #e2e8f2;
  overflow: hidden;
}
.meter-fill {
  height: 100%;
  background: #178a62;
  border-radius: 999px;
  transition: width 0.2s ease;
}
.dual-metric {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}
.sub-metric {
  border: 1px solid #e1e8f4;
  border-radius: 8px;
  background: #ffffff;
  padding: 8px;
  text-align: left;
  font: inherit;
  color: inherit;
  display: grid;
  gap: 2px;
  cursor: pointer;
  min-width: 0;
}
.sub-metric:hover {
  border-color: #9ab9e4;
}
.sub-metric small,
.sub-metric span {
  font-size: 11px;
  color: #627089;
}
.sub-metric strong {
  font-size: 18px;
  color: #152238;
}
.pill {
  display: inline-block;
  font-size: 12px;
  line-height: 1.2;
  padding: 3px 8px;
  border-radius: 999px;
  white-space: nowrap;
}
.pill.ok {
  background: #e7f6ee;
  color: #127251;
}
.pill.warn {
  background: #fff3e0;
  color: #9a5700;
}
.pill.danger {
  background: #fdecec;
  color: #ad2828;
}
.pill.info,
.pill.neutral {
  background: #e8f0fc;
  color: #1f4f94;
}
.text-danger {
  color: #ad2828;
  font-weight: 600;
}
.text-warn {
  color: #9a5700;
  font-weight: 600;
}
.quick-links {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 16px 0;
}
.quick-links .el-button {
  margin-left: 0;
}
.issues-box {
  border-top: 1px solid #edf0f6;
  padding-top: 16px;
}
.issues-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.issues-head h2 {
  margin: 0;
  font-size: 16px;
}
.all-good {
  margin: 0;
  padding: 12px 14px;
  border-radius: 10px;
  background: #ebf8f1;
  color: #127251;
  font-size: 14px;
}
.issue-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: 8px;
}
.issue-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 12px;
  border-radius: 10px;
  background: #f8fafd;
  border: 1px solid #e7edf6;
  min-width: 0;
}
.issue-item.danger {
  border-color: #f6d3d3;
  background: #fff8f8;
}
.issue-item.warn {
  border-color: #f3dfc1;
  background: #fffbf4;
}
.issue-body {
  display: grid;
  gap: 4px;
  min-width: 0;
}
.issue-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.issue-title-row strong {
  font-size: 14px;
  color: #182337;
  overflow-wrap: anywhere;
}
.issue-detail {
  font-size: 12px;
  color: #5b6982;
  overflow-wrap: anywhere;
}
.issue-action {
  flex-shrink: 0;
}
.probe-note {
  margin: 12px 0 0;
  font-size: 12px;
  color: #627089;
}
@media (max-width: 1120px) {
  .stat-cards {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
@media (max-width: 760px) {
  .overview-panel {
    padding: 14px;
  }
  .stat-cards {
    grid-template-columns: minmax(0, 1fr);
  }
  .issue-item {
    flex-direction: column;
    align-items: flex-start;
  }
  .quick-links .el-button {
    min-height: 36px;
  }
}
</style>
