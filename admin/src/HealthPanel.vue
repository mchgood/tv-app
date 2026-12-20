<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { ElButton, ElInput, ElMessage } from "element-plus";
import { Connection, Refresh, Search } from "@element-plus/icons-vue";
import {
  authenticated,
  request,
  type HealthChannel,
  type HealthLine,
  type HealthSnapshot,
} from "./api";

const props = defineProps<{
  draftVersion: number;
}>();
const emit = defineEmits<{ expired: []; changed: [] }>();

const state = ref<HealthSnapshot>();
const busy = ref(false);
const keyword = ref("");
const filterMode = ref<"all" | "issue" | "family">("all");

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

function statusLabel(line: HealthLine): string {
  if (line.status === "ok") return "正常";
  if (line.status === "failed") {
    return line.familyOnly ? "服务端不可达" : "检测失败";
  }
  return "未检测";
}

function statusPillClass(line: HealthLine): string {
  if (line.status === "ok") return "ht-pill-ok";
  if (line.status === "failed") {
    return line.familyOnly ? "ht-pill-indigo" : "ht-pill-danger";
  }
  return "ht-pill-neutral";
}

const filteredChannels = computed(() => {
  const list = state.value?.channels ?? [];
  const q = keyword.value.trim().toLowerCase();
  return list.filter((ch) => {
    if (filterMode.value === "issue") {
      if (!ch.lines.some((l) => l.status === "failed" || l.degraded)) {
        return false;
      }
    } else if (filterMode.value === "family") {
      if (!ch.familyOnly && !ch.lines.some((l) => l.familyOnly)) {
        return false;
      }
    }
    if (!q) return true;
    return (
      ch.name.toLowerCase().includes(q) ||
      ch.group.toLowerCase().includes(q) ||
      ch.lines.some((l) => l.url.toLowerCase().includes(q))
    );
  });
});

async function run(action: () => Promise<void>) {
  if (busy.value) return;
  busy.value = true;
  try {
    await action();
  } catch (error) {
    if (!authenticated()) emit("expired");
    ElMessage.error(
      error instanceof Error && !(error instanceof TypeError)
        ? error.message
        : "无法连接健康检测服务",
    );
  } finally {
    busy.value = false;
  }
}

async function load() {
  state.value = await request<HealthSnapshot>("health");
}

function checkAll() {
  run(async () => {
    state.value = await request<HealthSnapshot>("health/check", "POST");
    emit("changed");
    ElMessage.success("服务端线路健康检测已完成");
  });
}

function checkChannel(channel: HealthChannel) {
  run(async () => {
    state.value = await request<HealthSnapshot>("health/check", "POST", {
      channelId: channel.channelId,
    });
    emit("changed");
    ElMessage.success(`已完成「${channel.name}」线路检测`);
  });
}

function toggleFamilyOnly(channel: HealthChannel, line: HealthLine) {
  if (channel.familyOnly) {
    ElMessage.info("该频道已整体设为家庭专属，可在编辑频道中调整");
    return;
  }
  run(async () => {
    const next = !line.familyOnly;
    state.value = await request<HealthSnapshot>(
      "health/lines/" + encodeURIComponent(line.lineId),
      "PUT",
      { familyOnly: next },
    );
    emit("changed");
    ElMessage.success(
      next
        ? "已设为家庭专属线路，服务端不可达时不再降级"
        : "已恢复为普通公网线路",
    );
  });
}

onMounted(() => run(load));
watch(
  () => props.draftVersion,
  () => {
    if (authenticated()) run(load);
  },
);
</script>

<template>
  <section id="section-health" class="ht-page">
    <header class="ht-page-header">
      <div>
        <h1 class="ht-page-title">播放源健康检测</h1>
        <p class="ht-page-desc">
          探测来源：服务端 · 连续失败 {{ state?.degradeThreshold ?? 2 }} 次自动降级（家庭专属线路除外） · 最近检测：{{
            formatTime(state?.lastCheckedAt ?? null)
          }}
        </p>
      </div>
      <div class="ht-page-actions">
        <el-button :icon="Refresh" :disabled="busy" @click="run(load)"
          >刷新状态</el-button
        >
        <el-button
          type="primary"
          :icon="Connection"
          :loading="busy"
          :disabled="!state?.channels.length"
          @click="checkAll"
          >一键检测</el-button
        >
      </div>
    </header>

    <p class="ht-banner ht-banner-info">
      {{
        state?.probeNotice ??
        "检测结果仅代表服务器所在网络，家庭专属线路以电视端实际播放为准。"
      }}
    </p>

    <div v-if="state" class="ht-metrics">
      <div class="ht-metric">
        <span class="ht-metric-label">线路总数</span>
        <strong class="ht-metric-value">{{ state.summary.totalLines }}</strong>
      </div>
      <div class="ht-metric ht-metric-ok">
        <span class="ht-metric-label">正常可用</span>
        <strong class="ht-metric-value">{{ state.summary.okLines }}</strong>
      </div>
      <div class="ht-metric ht-metric-danger">
        <span class="ht-metric-label">失败 / 不可达</span>
        <strong class="ht-metric-value">{{ state.summary.failedLines }}</strong>
      </div>
      <div class="ht-metric ht-metric-warn">
        <span class="ht-metric-label">已自动降级</span>
        <strong class="ht-metric-value">{{
          state.summary.degradedLines
        }}</strong>
      </div>
      <div class="ht-metric ht-metric-indigo">
        <span class="ht-metric-label">家庭专属</span>
        <strong class="ht-metric-value">{{
          state.summary.familyOnlyLines
        }}</strong>
      </div>
    </div>

    <div v-if="state" class="ht-card">
      <div class="filter-bar">
        <div class="seg-tabs">
          <button
            type="button"
            class="seg-btn"
            :class="{ active: filterMode === 'all' }"
            @click="filterMode = 'all'"
          >
            全部频道
          </button>
          <button
            type="button"
            class="seg-btn"
            :class="{ active: filterMode === 'issue' }"
            @click="filterMode = 'issue'"
          >
            仅看异常 / 降级
          </button>
          <button
            type="button"
            class="seg-btn"
            :class="{ active: filterMode === 'family' }"
            @click="filterMode = 'family'"
          >
            仅看家庭专属
          </button>
        </div>
        <div class="search-box">
          <el-input
            v-model="keyword"
            placeholder="搜索频道名、分类或线路地址"
            :prefix-icon="Search"
            clearable
          />
        </div>
      </div>

      <div v-if="!state.channels.length" class="ht-empty">
        暂无直播频道，请先在「直播频道」中添加频道后再执行健康检测。
      </div>

      <div v-else-if="!filteredChannels.length" class="ht-empty">
        当前筛选条件下没有匹配的频道或线路。
      </div>

      <div v-else class="channel-list">
        <div
          v-for="ch in filteredChannels"
          :key="ch.channelId"
          class="channel-card"
        >
          <div class="channel-head">
            <div class="channel-title">
              <strong>{{ ch.name }}</strong>
              <span class="ht-pill ht-pill-neutral">{{ ch.group }}</span>
              <span v-if="ch.familyOnly" class="ht-pill ht-pill-indigo"
                >家庭专属频道</span
              >
            </div>
            <el-button
              link
              type="primary"
              :disabled="busy"
              @click="checkChannel(ch)"
              >仅测此台</el-button
            >
          </div>

          <div class="line-list">
            <div v-for="line in ch.lines" :key="line.lineId" class="line-item">
              <div class="line-top">
                <div class="badges">
                  <span class="ht-pill" :class="statusPillClass(line)">{{
                    statusLabel(line)
                  }}</span>
                  <span v-if="line.degraded" class="ht-pill ht-pill-warn"
                    >已降级（顺位 {{ line.originalPriority }} →
                    {{ line.effectivePriority }}）</span
                  >
                  <span v-else class="ht-pill ht-pill-neutral"
                    >优先级 {{ line.effectivePriority }}</span
                  >
                  <span v-if="line.familyOnly" class="ht-pill ht-pill-indigo"
                    >家庭专属</span
                  >
                </div>
                <el-button
                  link
                  size="small"
                  :disabled="busy || ch.familyOnly"
                  @click="toggleFamilyOnly(ch, line)"
                  >{{
                    line.familyOnly ? "取消家庭专属" : "标为家庭专属"
                  }}</el-button
                >
              </div>

              <div class="line-url ht-mono">{{ line.url }}</div>

              <div class="line-meta">
                <span
                  >延迟：{{
                    line.latencyMs != null ? line.latencyMs + " ms" : "-"
                  }}</span
                >
                <span>分辨率：{{ line.resolution ?? "-" }}</span>
                <span>连续失败：{{ line.consecutiveFailures }}</span>
                <span>检测时间：{{ formatTime(line.checkedAt) }}</span>
              </div>

              <div v-if="line.note || line.error" class="line-note">
                <span v-if="line.note" class="note-text">{{ line.note }}</span>
                <span v-if="line.error" class="error-text"
                  >摘要：{{ line.error }}</span
                >
              </div>
            </div>
          </div>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.filter-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 16px;
}

.seg-tabs {
  display: inline-flex;
  background: var(--ht-surface-subtle);
  border: 1px solid var(--ht-border);
  padding: 3px;
  border-radius: 10px;
  gap: 2px;
  flex-wrap: wrap;
}

.seg-btn {
  border: 0;
  background: transparent;
  color: var(--ht-text-secondary);
  font: inherit;
  font-size: 13px;
  font-weight: 500;
  padding: 6px 12px;
  border-radius: 7px;
  cursor: pointer;
}

.seg-btn.active {
  background: var(--ht-surface);
  color: var(--ht-primary);
  font-weight: 600;
  box-shadow: var(--ht-shadow-xs);
}

.search-box {
  width: min(280px, 100%);
  flex: 0 1 280px;
}

.channel-list {
  display: grid;
  gap: 14px;
}

.channel-card {
  border: 1px solid var(--ht-border);
  border-radius: var(--ht-radius-md);
  padding: 16px;
  background: var(--ht-surface-subtle);
  display: grid;
  gap: 12px;
}

.channel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.channel-title {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.channel-title strong {
  font-size: 15px;
  color: var(--ht-text);
}

.line-list {
  display: grid;
  gap: 10px;
}

.line-item {
  background: var(--ht-surface);
  border: 1px solid var(--ht-border);
  border-radius: var(--ht-radius-sm);
  padding: 12px 14px;
  display: grid;
  gap: 8px;
}

.line-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.badges {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.line-url {
  color: var(--ht-text-secondary);
}

.line-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 16px;
  font-size: 12.5px;
  color: var(--ht-text-muted);
}

.line-note {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 14px;
  font-size: 12.5px;
}

.note-text {
  color: var(--ht-indigo);
}

.error-text {
  color: var(--ht-danger);
}

@media (max-width: 640px) {
  .search-box {
    flex: 1 1 100%;
    width: 100%;
  }
}
</style>
