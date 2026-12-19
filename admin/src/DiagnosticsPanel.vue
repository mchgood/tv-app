<script setup lang="ts">
import { onMounted, ref } from "vue";
import { ElButton, ElInput, ElMessage } from "element-plus";
import {
  authenticated,
  request,
  type DiagnosticEvent,
  type DiagnosticsResponse,
} from "./api";

type DeviceRow = { deviceId: string; enabled: boolean };
type DeviceOverview = { devices: DeviceRow[] };

const emit = defineEmits(["expired"]);
const events = ref<DiagnosticEvent[]>([]);
const devices = ref<DeviceRow[]>([]);
const deviceFilter = ref("");
const busy = ref(false);
const maxStored = ref(2000);

const reasonLabels: Record<string, string> = {
  FIRST_FRAME_TIMEOUT: "首帧超时",
  STALL_SWITCH: "卡顿换线",
  DECODER_ERROR: "解码异常",
  ALL_LINES_FAILED: "全线路失败",
  NETWORK_ERROR: "网络异常",
  SOURCE_ERROR: "播放源异常",
  PLAYBACK_ERROR: "播放异常",
};

function formatReason(reason: string): string {
  const label = reasonLabels[reason];
  return label ? `${label}（${reason}）` : reason;
}

function formatTime(ms: number | null): string {
  if (ms == null || ms <= 0) return "未记录";
  const d = new Date(ms);
  if (Number.isNaN(d.getTime())) return "未记录";
  return d.toLocaleString("zh-CN", { hour12: false });
}

function formatDuration(ms: number | null): string {
  return ms == null ? "未出首帧" : `${ms} ms`;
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
        : "无法连接诊断服务",
    );
  } finally {
    busy.value = false;
  }
}

async function loadDiagnostics() {
  const params = new URLSearchParams();
  const id = deviceFilter.value.trim();
  if (id) params.set("deviceId", id);
  const query = params.toString() ? `?${params.toString()}` : "";
  const [diag, overview] = await Promise.all([
    request<DiagnosticsResponse>(`diagnostics${query}`),
    request<DeviceOverview>("devices").catch(() => ({ devices: [] })),
  ]);
  events.value = diag.events;
  maxStored.value = diag.maxStored;
  devices.value = overview.devices;
}

function search() {
  run(loadDiagnostics);
}

function resetFilter() {
  deviceFilter.value = "";
  run(loadDiagnostics);
}

function pickDevice(id: string) {
  deviceFilter.value = id;
  run(loadDiagnostics);
}

onMounted(() => run(loadDiagnostics));
</script>

<template>
  <section class="diag-section">
    <header>
      <div>
        <h1>诊断中心</h1>
        <small>
          仅展示已在电视端明确授权的匿名故障事件（保留最近
          {{ maxStored }} 条，不含观看历史、搜索记录、播放地址与凭据）
        </small>
      </div>
      <div>
        <el-button :disabled="busy" @click="run(loadDiagnostics)"
          >刷新诊断</el-button
        >
      </div>
    </header>

    <form class="diag-filter" @submit.prevent="search">
      <div class="filter-input">
        <el-input
          v-model.trim="deviceFilter"
          placeholder="按匿名设备编号筛选（可填完整编号）"
          clearable
          :disabled="busy"
          @clear="resetFilter"
        />
      </div>
      <div class="filter-actions">
        <el-button type="primary" native-type="submit" :loading="busy"
          >筛选</el-button
        >
        <el-button :disabled="busy || !deviceFilter" @click="resetFilter"
          >重置</el-button
        >
      </div>
    </form>

    <div v-if="devices.length" class="device-chips">
      <span class="chips-label">已登记设备：</span>
      <button
        v-for="d in devices"
        :key="d.deviceId"
        type="button"
        class="chip"
        :class="{ active: deviceFilter === d.deviceId }"
        :disabled="busy"
        @click="pickDevice(d.deviceId)"
      >
        末8位 {{ d.deviceId.slice(-8) }}
      </button>
    </div>

    <p v-if="!events.length" class="empty-hint">
      {{
        deviceFilter
          ? "该匿名设备暂无已授权的故障诊断事件。"
          : "暂无已授权的故障诊断事件。家人可在电视端“设置”中按需开启“允许远程故障诊断”。"
      }}
    </p>

    <div v-else class="event-list">
      <div v-for="item in events" :key="item.id" class="event-card">
        <div class="event-head">
          <strong class="reason-tag">{{
            formatReason(item.failureReason)
          }}</strong>
          <span class="event-time">{{ formatTime(item.occurredAtMs) }}</span>
        </div>

        <dl class="event-grid">
          <div>
            <dt>匿名设备编号</dt>
            <dd class="mono">{{ item.deviceId }}</dd>
          </div>
          <div>
            <dt>设备型号</dt>
            <dd>{{ item.deviceModel }}</dd>
          </div>
          <div>
            <dt>系统 / 应用版本</dt>
            <dd>Android {{ item.androidVersion }} · v{{ item.appVersion }}</dd>
          </div>
          <div>
            <dt>配置版本与刷新时间</dt>
            <dd>
              {{
                item.configRevision != null
                  ? "v" + item.configRevision
                  : "未记录"
              }}
              · {{ formatTime(item.configRefreshedAtMs) }}
            </dd>
          </div>
          <div>
            <dt>线路编号</dt>
            <dd class="mono">{{ item.lineId || "未记录" }}</dd>
          </div>
          <div>
            <dt>解码异常</dt>
            <dd class="mono">{{ item.decoderError || "无" }}</dd>
          </div>
          <div>
            <dt>首帧耗时</dt>
            <dd>{{ formatDuration(item.firstFrameMs) }}</dd>
          </div>
          <div>
            <dt>卡顿次数</dt>
            <dd>{{ item.stallCount }} 次</dd>
          </div>
        </dl>
      </div>
    </div>
  </section>
</template>

<style scoped>
.diag-section {
  display: grid;
  gap: 18px;
}
.diag-filter {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
}
.filter-input {
  flex: 1 1 240px;
  min-width: 0;
}
.filter-actions {
  display: flex;
  gap: 8px;
}
.device-chips {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.chips-label {
  font-size: 13px;
  color: #627089;
}
.chip {
  border: 1px solid #cfd7e6;
  background: #f6f8fc;
  color: #213757;
  border-radius: 999px;
  padding: 5px 12px;
  font-size: 13px;
  cursor: pointer;
}
.chip.active {
  border-color: #234674;
  background: #234674;
  color: white;
}
.empty-hint {
  margin: 8px 0;
  color: #627089;
}
.event-list {
  display: grid;
  gap: 14px;
}
.event-card {
  border: 1px solid #e5eaf3;
  border-radius: 10px;
  padding: 16px;
  background: #fafcff;
  display: grid;
  gap: 12px;
  min-width: 0;
}
.event-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.reason-tag {
  background: #fff1f0;
  color: #b42318;
  border: 1px solid #ffd5d2;
  padding: 4px 10px;
  border-radius: 6px;
  font-size: 13px;
  overflow-wrap: anywhere;
}
.event-time {
  font-size: 13px;
  color: #627089;
}
.event-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(210px, 1fr));
  gap: 10px 16px;
  margin: 0;
}
.event-grid > div {
  min-width: 0;
}
dt {
  font-size: 12px;
  color: #627089;
  margin-bottom: 3px;
}
dd {
  margin: 0;
  color: #182337;
  font-size: 14px;
  overflow-wrap: anywhere;
}
.mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 13px;
}
@media (max-width: 760px) {
  .diag-section {
    padding: 16px 14px;
  }
  .event-grid {
    grid-template-columns: 1fr;
  }
}
</style>
