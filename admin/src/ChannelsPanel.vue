<script setup lang="ts">
import { computed, ref, watch } from "vue";
import {
  ElButton,
  ElCheckbox,
  ElDialog,
  ElInput,
  ElInputNumber,
  ElMessage,
  ElMessageBox,
} from "element-plus";
import {
  Clock,
  Plus,
  Refresh,
  Search,
  Setting,
  Upload,
} from "@element-plus/icons-vue";
import { request, type Channel, type Draft } from "./api";

const props = defineProps<{
  draft: Draft;
  busy: boolean;
  blank: () => Channel;
  run: (action: () => Promise<void>) => Promise<void>;
}>();

const emit = defineEmits<{
  saved: [draft: Draft];
  refresh: [];
  publish: [];
  openGuide: [channel: Channel];
}>();

const editing = ref(false);
const form = ref<Channel>(props.blank());
const backups = ref("");
const history = ref<{ revision: number; count: number }[]>([]);
const showVersions = ref(false);
const showPolicy = ref(false);
const keyword = ref("");
const activeGroup = ref("全部");

const policy = ref({ firstFrameMs: 5000, stallMs: 8000, retryMs: 30000 });

function syncPolicy() {
  policy.value = {
    ...(props.draft.playback ?? {
      firstFrameMs: 5000,
      stallMs: 8000,
      retryMs: 30000,
    }),
  };
}

watch(() => props.draft, syncPolicy, { immediate: true });

const groups = computed(() => {
  const counts = new Map<string, number>();
  for (const c of props.draft.channels) {
    const g = c.group?.trim() || "直播";
    counts.set(g, (counts.get(g) ?? 0) + 1);
  }
  return [
    { name: "全部", count: props.draft.channels.length },
    ...Array.from(counts.entries()).map(([name, count]) => ({ name, count })),
  ];
});

watch(groups, (list) => {
  if (!list.some((g) => g.name === activeGroup.value)) {
    activeGroup.value = "全部";
  }
});

const isFiltering = computed(
  () => activeGroup.value !== "全部" || keyword.value.trim().length > 0,
);

const filteredChannels = computed(() => {
  const q = keyword.value.trim().toLowerCase();
  return props.draft.channels
    .map((channel, index) => ({ channel, index }))
    .filter(({ channel }) => {
      const g = channel.group?.trim() || "直播";
      if (activeGroup.value !== "全部" && g !== activeGroup.value) return false;
      if (!q) return true;
      return (
        channel.name.toLowerCase().includes(q) ||
        g.toLowerCase().includes(q) ||
        String(channel.number ?? "").includes(q)
      );
    });
});

const totalLines = computed(() =>
  props.draft.channels.reduce(
    (sum, c) => sum + 1 + (c.backups?.length ?? 0),
    0,
  ),
);

const defaultChannelName = computed(
  () =>
    props.draft.channels.find((c) => c.id === props.draft.defaultChannelId)
      ?.name ?? "未设置",
);

async function save(
  channels: Channel[],
  defaultChannelId: string | null,
  playback = props.draft.playback,
) {
  const next = await request<Draft>("channels", "PUT", {
    channels,
    playback,
    defaultChannelId,
    guide: props.draft.guide?.filter((row) =>
      channels.some((c) => c.id === row.channelId),
    ),
    version: props.draft.version,
  });
  editing.value = false;
  emit("saved", next);
  ElMessage.success("草稿已保存，发布后电视生效");
}

function edit(c = props.blank()) {
  form.value = { group: "直播", familyOnly: false, ...c, public: false };
  backups.value = (c.backups ?? []).join("\n");
  editing.value = true;
}

function submit() {
  props.run(async () => {
    const channels = [...props.draft.channels];
    const index = channels.findIndex((c) => c.id === form.value.id);
    const nextBackups = backups.value
      .split("\n")
      .map((x) => x.trim())
      .filter(Boolean);
    const allUrls = new Set([form.value.url, ...nextBackups]);
    const familyOnlyUrls = (form.value.familyOnlyUrls ?? []).filter((u) =>
      allUrls.has(u),
    );
    channels[index < 0 ? channels.length : index] = {
      ...form.value,
      logo: form.value.logo || undefined,
      backups: nextBackups,
      familyOnly: form.value.familyOnly ? true : undefined,
      familyOnlyUrls: familyOnlyUrls.length ? familyOnlyUrls : undefined,
    };
    await save(channels, props.draft.defaultChannelId ?? form.value.id);
  });
}

function move(index: number) {
  if (index <= 0) return;
  const rows = [...props.draft.channels];
  rows.splice(index - 1, 0, ...rows.splice(index, 1));
  props.run(() => save(rows, props.draft.defaultChannelId));
}

function remove(c: Channel) {
  props.run(async () => {
    const next = props.draft.channels.filter((row) => row.id !== c.id);
    const current = props.draft.defaultChannelId === c.id;
    await ElMessageBox.confirm(
      "删除「" +
        c.name +
        "」？" +
        (current && next.length
          ? "将改用「" + next[0].name + "」作为默认频道。"
          : ""),
      "删除频道",
      { confirmButtonText: "确认删除", cancelButtonText: "取消" },
    );
    await save(
      next,
      current ? (next[0]?.id ?? null) : props.draft.defaultChannelId,
    );
  });
}

function openVersions() {
  props.run(async () => {
    history.value = await request("releases");
    showVersions.value = true;
  });
}

function restore(id: number) {
  props.run(async () => {
    await ElMessageBox.confirm(
      "将覆盖当前频道及片库草稿并重新发布为新版本。",
      "恢复版本 v" + id,
      { confirmButtonText: "恢复并发布", cancelButtonText: "取消" },
    );
    const { version, revision } = props.draft;
    const next = await request<Draft>("releases/" + id + "/rollback", "POST", {
      version,
      revision,
    });
    emit("saved", next);
    showVersions.value = false;
    ElMessage.success("已恢复并发布");
  });
}

function savePolicy() {
  props.run(async () => {
    await save(props.draft.channels, props.draft.defaultChannelId, policy.value);
    showPolicy.value = false;
  });
}
</script>

<template>
  <section id="section-channels" class="ht-page">
    <header class="ht-page-header">
      <div>
        <h1 class="ht-page-title">直播频道</h1>
        <p class="ht-page-desc">
          管理电视频道列表、默认频道、多备用线路与节目单。草稿 v{{
            draft.version
          }}
          ·
          <span class="release-tag">{{
            draft.revision ? "已发布 v" + draft.revision : "尚未发布"
          }}</span>
        </p>
      </div>
      <div class="ht-page-actions">
        <el-button :icon="Refresh" :disabled="busy" @click="emit('refresh')"
          >刷新</el-button
        >
        <el-button :icon="Setting" :disabled="busy" @click="showPolicy = !showPolicy"
          >播放策略</el-button
        >
        <el-button :icon="Clock" :disabled="busy" @click="openVersions"
          >发布历史</el-button
        >
        <el-button :icon="Plus" :disabled="busy" @click="edit()"
          >添加频道</el-button
        >
        <el-button
          type="primary"
          :icon="Upload"
          :disabled="busy || !draft.channels.length"
          @click="emit('publish')"
          >发布配置</el-button
        >
      </div>
    </header>

    <!-- 关键指标概览 -->
    <div class="ht-metrics">
      <div class="ht-metric">
        <span class="ht-metric-label">草稿频道</span>
        <strong class="ht-metric-value">{{ draft.channels.length }}</strong>
      </div>
      <div class="ht-metric">
        <span class="ht-metric-label">播放线路总计</span>
        <strong class="ht-metric-value">{{ totalLines }}</strong>
      </div>
      <div class="ht-metric">
        <span class="ht-metric-label">默认起播频道</span>
        <strong class="ht-metric-value metric-text">{{
          defaultChannelName
        }}</strong>
      </div>
      <div class="ht-metric">
        <span class="ht-metric-label">已配节目单条目</span>
        <strong class="ht-metric-value">{{ draft.guide?.length ?? 0 }}</strong>
      </div>
    </div>

    <!-- 播放策略折叠卡片 -->
    <div v-if="showPolicy" class="ht-card policy-card">
      <div class="ht-card-head">
        <div>
          <h3 class="ht-card-title">播放容错策略</h3>
          <p class="ht-card-subtitle">
            控制电视端首帧等待、卡顿切线与断线重试的超时阈值，保存后需发布生效。
          </p>
        </div>
      </div>
      <div class="policy">
        <label class="ht-field">
          <span class="ht-field-label">首帧超时（毫秒）</span>
          <el-input-number
            v-model="policy.firstFrameMs"
            :min="1000"
            :max="60000"
            :step="500"
          />
        </label>
        <label class="ht-field">
          <span class="ht-field-label">卡顿超时（毫秒）</span>
          <el-input-number
            v-model="policy.stallMs"
            :min="1000"
            :max="60000"
            :step="500"
          />
        </label>
        <label class="ht-field">
          <span class="ht-field-label">重试间隔（毫秒）</span>
          <el-input-number
            v-model="policy.retryMs"
            :min="3000"
            :max="300000"
            :step="1000"
          />
        </label>
        <div class="policy-actions">
          <el-button type="primary" :disabled="busy" @click="savePolicy"
            >保存策略</el-button
          >
          <el-button :disabled="busy" @click="showPolicy = false"
            >收起</el-button
          >
        </div>
      </div>
    </div>

    <!-- 频道列表主卡片 -->
    <div class="ht-card">
      <div class="toolbar">
        <div class="group-tabs" role="tablist" aria-label="频道分组筛选">
          <button
            v-for="g in groups"
            :key="g.name"
            type="button"
            class="group-tab"
            :class="{ active: activeGroup === g.name }"
            @click="activeGroup = g.name"
          >
            {{ g.name }}
            <span>{{ g.count }}</span>
          </button>
        </div>
        <div class="search-box">
          <el-input
            v-model="keyword"
            placeholder="搜索台名或编号"
            :prefix-icon="Search"
            clearable
          />
        </div>
      </div>

      <div v-if="!draft.channels.length" class="ht-empty">
        暂无频道，点击右上角「添加频道」创建首个直播频道（它将自动成为默认频道）。
      </div>

      <div v-else-if="!filteredChannels.length" class="ht-empty">
        没有匹配当前筛选条件的频道，可清空搜索词或切回「全部」。
      </div>

      <div v-else class="channel-list">
        <article
          v-for="{ channel: c, index } in filteredChannels"
          :key="c.id"
          class="channel-row"
        >
          <div class="channel-main">
            <span class="channel-num">{{
              c.number != null ? String(c.number).padStart(2, "0") : "自动"
            }}</span>
            <div class="channel-info">
              <div class="channel-title-line">
                <strong class="channel-name">{{ c.name }}</strong>
                <mark v-if="c.id === draft.defaultChannelId" class="default-tag"
                  >默认频道</mark
                >
                <span v-if="c.familyOnly" class="ht-pill ht-pill-indigo"
                  >家庭专属</span
                >
              </div>
              <div class="channel-sub">
                <span class="ht-pill ht-pill-neutral">{{
                  c.group || "直播"
                }}</span>
                <span>{{ 1 + (c.backups?.length || 0) }} 条线路</span>
                <span v-if="draft.guide?.some((g) => g.channelId === c.id)">
                  · 已配节目单
                </span>
              </div>
            </div>
          </div>

          <div class="channel-actions">
            <el-button
              v-if="index > 0 && !isFiltering"
              :disabled="busy"
              link
              @click="move(index)"
              >上移</el-button
            >
            <el-button
              v-if="c.id !== draft.defaultChannelId"
              :disabled="busy"
              link
              type="primary"
              @click="run(() => save(draft.channels, c.id))"
              >设为默认</el-button
            >
            <el-button
              :disabled="busy"
              link
              type="primary"
              @click="emit('openGuide', c)"
              >节目单</el-button
            >
            <el-button :disabled="busy" link type="primary" @click="edit(c)"
              >编辑</el-button
            >
            <el-button :disabled="busy" link type="danger" @click="remove(c)"
              >删除</el-button
            >
          </div>
        </article>
      </div>

      <p class="footer-tip">
        发布配置后，电视端刷新配置即可同步新频道。电视已有上次观看记录时会优先恢复原频道。
      </p>
    </div>

    <!-- 发布历史弹窗 -->
    <el-dialog
      v-model="showVersions"
      title="发布历史"
      width="min(520px,94vw)"
    >
      <div v-if="!history.length" class="ht-empty">暂无发布记录</div>
      <div v-else class="history-list">
        <p v-for="h in history" :key="h.revision" class="history-row">
          <span>
            <strong>v{{ h.revision }}</strong> · {{ h.count }} 个频道
          </span>
          <el-button
            v-if="h.revision !== draft.revision"
            size="small"
            :disabled="busy"
            @click="restore(h.revision)"
            >恢复此版本</el-button
          >
          <span v-else class="ht-pill ht-pill-ok">当前版本</span>
        </p>
      </div>
    </el-dialog>

    <!-- 添加 / 编辑频道弹窗 -->
    <el-dialog
      v-model="editing"
      :title="
        draft.channels.some((c) => c.id === form.id) ? '编辑频道' : '添加频道'
      "
      width="min(500px,94vw)"
    >
      <form class="ht-dialog-form" @submit.prevent="submit">
        <label class="ht-field">
          <span class="ht-field-label">频道名称</span>
          <el-input
            v-model.trim="form.name"
            maxlength="64"
            placeholder="频道名称"
          />
        </label>
        <label class="ht-field">
          <span class="ht-field-label">主播放地址</span>
          <el-input
            v-model.trim="form.url"
            placeholder="公开播放地址"
            @input="form.public = false"
          />
        </label>
        <div class="two-col">
          <label class="ht-field">
            <span class="ht-field-label">频道分类</span>
            <el-input v-model.trim="form.group" placeholder="分类" />
          </label>
          <label class="ht-field">
            <span class="ht-field-label">频道号（留空自动）</span>
            <el-input-number
              v-model="form.number"
              :min="1"
              :max="9999"
              :precision="0"
              style="width: 100%"
            />
          </label>
        </div>
        <label class="ht-field">
          <span class="ht-field-label">台标地址（可选）</span>
          <el-input
            v-model.trim="form.logo"
            placeholder="公开台标地址（可选）"
            @input="form.public = false"
          />
        </label>
        <label class="ht-field">
          <span class="ht-field-label">备用线路（按优先级每行一条）</span>
          <el-input
            v-model="backups"
            type="textarea"
            :rows="3"
            placeholder="备用线路，每行一条，按优先级从上到下"
            @input="form.public = false"
          />
          <span class="ht-field-hint"
            >仅限获准的公开来源。请勿填写凭据、内网地址或带查询参数的链接。</span
          >
        </label>
        <el-checkbox v-model="form.familyOnly"
          >家庭专属频道（服务端不可达时不自动降级，以电视端为准）</el-checkbox
        >
        <el-checkbox v-model="form.public"
          >确认频道信息和线路可向所有人公开</el-checkbox
        >
        <div class="ht-dialog-footer">
          <el-button @click="editing = false">取消</el-button>
          <el-button
            native-type="submit"
            :loading="busy"
            type="primary"
            :disabled="!form.public || !form.name || !form.url"
            >保存草稿</el-button
          >
        </div>
      </form>
    </el-dialog>
  </section>
</template>

<style scoped>
.release-tag {
  font-weight: 600;
  color: var(--ht-primary);
}
.metric-text {
  font-size: 18px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.policy-card {
  background: var(--ht-surface-subtle);
}
.policy {
  display: flex;
  align-items: flex-end;
  gap: 16px;
  flex-wrap: wrap;
}
.policy-actions {
  display: flex;
  gap: 8px;
  margin-left: auto;
}
.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
  margin-bottom: 16px;
}
.group-tabs {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.group-tab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 12px;
  border-radius: 999px;
  border: 1px solid var(--ht-border);
  background: var(--ht-surface-subtle);
  color: var(--ht-text-secondary);
  font: inherit;
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  transition: all 0.15s ease;
}
.group-tab:hover {
  border-color: var(--ht-primary-border);
  color: var(--ht-primary);
}
.group-tab.active {
  background: var(--ht-primary);
  border-color: var(--ht-primary);
  color: #fff;
}
.group-tab span {
  font-size: 11px;
  opacity: 0.8;
  font-variant-numeric: tabular-nums;
}
.search-box {
  width: min(280px, 100%);
  flex: 0 1 280px;
}
.channel-list {
  display: grid;
}
.channel-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
  padding: 13px 10px;
  border-top: 1px solid var(--ht-border);
  border-radius: var(--ht-radius-sm);
  transition: background 0.12s ease;
}
.channel-row:first-child {
  border-top: 0;
}
.channel-row:hover {
  background: var(--ht-surface-subtle);
}
.channel-main {
  display: flex;
  align-items: center;
  gap: 14px;
  min-width: 0;
  flex: 1 1 240px;
}
.channel-num {
  min-width: 44px;
  height: 34px;
  padding: 0 8px;
  border-radius: 9px;
  background: var(--ht-primary-soft);
  color: var(--ht-primary);
  font-weight: 700;
  font-size: 13px;
  font-variant-numeric: tabular-nums;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}
.channel-info {
  display: grid;
  gap: 4px;
  min-width: 0;
}
.channel-title-line {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.channel-name {
  font-size: 15px;
  font-weight: 600;
  color: var(--ht-text);
  overflow-wrap: anywhere;
}
.default-tag {
  background: var(--ht-ok-soft);
  color: var(--ht-ok);
  border: 1px solid var(--ht-ok-border);
  border-radius: 999px;
  padding: 1px 9px;
  font-size: 12px;
  font-weight: 600;
}
.channel-sub {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 12.5px;
  color: var(--ht-text-muted);
}
.channel-actions {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.footer-tip {
  margin: 16px 0 0;
  padding-top: 14px;
  border-top: 1px solid var(--ht-border);
  font-size: 12.5px;
  color: var(--ht-text-muted);
}
.history-list {
  display: grid;
  gap: 8px;
}
.history-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin: 0;
  padding: 10px 12px;
  border: 1px solid var(--ht-border);
  border-radius: var(--ht-radius-sm);
  background: var(--ht-surface-subtle);
}
.two-col {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}
@media (max-width: 640px) {
  .two-col {
    grid-template-columns: 1fr;
  }
  .search-box {
    flex: 1 1 100%;
    width: 100%;
  }
  .channel-row {
    padding: 12px 4px;
  }
}
</style>
