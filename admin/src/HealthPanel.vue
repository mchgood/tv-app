<script setup lang="ts">
import { onMounted, ref, watch } from "vue";
import { ElButton, ElMessage } from "element-plus";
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
  <section id="section-health" class="health-panel">
    <header>
      <div>
        <h2>播放源健康检测</h2>
        <small>
          探测来源：服务端 · 连续失败
          {{ state?.degradeThreshold ?? 2 }} 次自动降级（家庭专属线路除外） ·
          最近检测：{{ formatTime(state?.lastCheckedAt ?? null) }}
        </small>
      </div>
      <div class="actions">
        <el-button :disabled="busy" @click="run(load)">刷新状态</el-button>
        <el-button
          type="primary"
          :loading="busy"
          :disabled="!state?.channels.length"
          @click="checkAll"
          >一键检测</el-button
        >
      </div>
    </header>

    <p class="notice">
      {{
        state?.probeNotice ??
        "检测结果仅代表服务器所在网络，家庭专属线路以电视端实际播放为准。"
      }}
    </p>

    <div v-if="state" class="summary-grid">
      <div class="stat">
        <span>线路总数</span>
        <strong>{{ state.summary.totalLines }}</strong>
      </div>
      <div class="stat ok">
        <span>正常</span>
        <strong>{{ state.summary.okLines }}</strong>
      </div>
      <div class="stat warn">
        <span>失败 / 不可达</span>
        <strong>{{ state.summary.failedLines }}</strong>
      </div>
      <div class="stat degraded">
        <span>已降级</span>
        <strong>{{ state.summary.degradedLines }}</strong>
      </div>
      <div class="stat family">
        <span>家庭专属</span>
        <strong>{{ state.summary.familyOnlyLines }}</strong>
      </div>
    </div>

    <p v-if="state && !state.channels.length" class="empty">
      暂无直播频道，请先在上方添加频道后再执行健康检测。
    </p>

    <div v-if="state && state.channels.length" class="channel-list">
      <div
        v-for="ch in state.channels"
        :key="ch.channelId"
        class="channel-card"
      >
        <div class="channel-head">
          <div class="channel-title">
            <strong>{{ ch.name }} · {{ ch.group }}</strong>
            <span v-if="ch.familyOnly" class="badge family">家庭专属频道</span>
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
                <span class="badge" :class="line.status">{{
                  statusLabel(line)
                }}</span>
                <span v-if="line.degraded" class="badge degraded"
                  >已降级（顺位 {{ line.originalPriority }} →
                  {{ line.effectivePriority }}）</span
                >
                <span v-else class="badge neutral"
                  >优先级 {{ line.effectivePriority }}</span
                >
                <span v-if="line.familyOnly" class="badge family"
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

            <div class="line-url">{{ line.url }}</div>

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
  </section>
</template>

<style scoped>
.health-panel {
  margin-top: 24px;
}
.health-panel header {
  margin-bottom: 12px;
}
h2 {
  margin: 0 0 6px;
  font-size: 20px;
}
.actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}
.notice {
  margin: 0 0 16px;
  padding: 10px 12px;
  background: #f0f5fc;
  color: #214a80;
  border-radius: 8px;
  font-size: 13px;
}
.summary-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(110px, 1fr));
  gap: 10px;
  margin-bottom: 18px;
}
.stat {
  background: #f7f9fc;
  border-radius: 10px;
  padding: 10px 12px;
  display: grid;
  gap: 4px;
}
.stat span {
  font-size: 12px;
  color: #627089;
}
.stat strong {
  font-size: 20px;
  color: #182337;
}
.stat.ok strong {
  color: #127251;
}
.stat.warn strong {
  color: #b43c3c;
}
.stat.degraded strong {
  color: #b86600;
}
.stat.family strong {
  color: #234674;
}
.channel-list {
  display: grid;
  gap: 14px;
}
.channel-card {
  display: grid;
  gap: 10px;
  padding: 14px 0;
  border-top: 1px solid #edf0f6;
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
  min-width: 0;
}
.line-list {
  display: grid;
  gap: 10px;
}
.line-item {
  background: #f8fafd;
  border: 1px solid #e7edf6;
  border-radius: 10px;
  padding: 12px;
  display: grid;
  gap: 8px;
  min-width: 0;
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
.badge {
  display: inline-block;
  font-size: 12px;
  padding: 2px 8px;
  border-radius: 999px;
  white-space: nowrap;
}
.badge.ok {
  background: #e7f6ee;
  color: #127251;
}
.badge.failed {
  background: #fdecec;
  color: #ad2828;
}
.badge.unknown,
.badge.neutral {
  background: #edf0f6;
  color: #4f5e76;
}
.badge.degraded {
  background: #fff3e0;
  color: #9a5700;
}
.badge.family {
  background: #e5effd;
  color: #1f4f94;
}
.line-url {
  font-size: 13px;
  color: #2c3a52;
  overflow-wrap: anywhere;
  word-break: break-word;
}
.line-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 16px;
  font-size: 12px;
  color: #5a6880;
}
.line-note {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 14px;
  font-size: 12px;
  overflow-wrap: anywhere;
}
.note-text {
  color: #1f4f94;
}
.error-text {
  color: #ad2828;
}
@media (max-width: 760px) {
  .summary-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .health-panel {
    padding: 14px;
  }
}
</style>
