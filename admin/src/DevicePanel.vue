<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { ElButton, ElMessage, ElMessageBox } from "element-plus";
import { Refresh } from "@element-plus/icons-vue";
import {
  authenticated,
  request,
  type DeviceGroup,
  type DeviceItem,
} from "./api";

type Policy = {
  limit: number | null;
  graceDays: number;
  devices: DeviceItem[];
};

const props = defineProps<{
  groups: DeviceGroup[];
}>();
const emit = defineEmits(["expired", "moved", "changed"]);

const state = ref<Policy>();
const busy = ref(false);

const enabledCount = computed(
  () => state.value?.devices.filter((d) => d.enabled).length ?? 0,
);
const disabledCount = computed(
  () => state.value?.devices.filter((d) => !d.enabled).length ?? 0,
);

async function load() {
  state.value = await request<Policy>("devices");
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
        : "无法连接设备服务",
    );
  } finally {
    busy.value = false;
  }
}

function save() {
  const data = state.value!;
  run(async () => {
    await request("devices", "PUT", {
      limit:
        data.limit == null || String(data.limit) === "" ? null : data.limit,
      graceDays: data.graceDays,
    });
    ElMessage.success("设备策略已保存");
    emit("changed");
  });
}

function toggle(device: DeviceItem) {
  run(async () => {
    const enabled = !device.enabled;
    await request("devices/" + device.deviceId, "PUT", { enabled });
    device.enabled = enabled;
    emit("changed");
  });
}

function changeGroup(device: DeviceItem, rawGroupId: string) {
  const nextGroupId = rawGroupId || null;
  run(async () => {
    await request("devices/" + device.deviceId, "PUT", {
      currentPin: props.groups.find((g) => g.groupId === device.groupId)
        ?.overrides.family?.pinRequired
        ? (
            await ElMessageBox.prompt("请输入原分组家庭 PIN", "移出分组", {
              inputType: "password",
            })
          ).value
        : undefined,
      groupId: nextGroupId,
    });
    device.groupId = nextGroupId;
    ElMessage.success("设备分组已更新");
    emit("moved");
  });
}

defineExpose({ reload: () => run(load) });
onMounted(() => run(load));
</script>

<template>
  <section id="section-devices" class="ht-page">
    <header class="ht-page-header">
      <div>
        <h1 class="ht-page-title">设备管理</h1>
        <p class="ht-page-desc">
          管理家庭电视的接入配额、离线宽限期、启停状态及所属家庭分组。
        </p>
      </div>
      <div class="ht-page-actions">
        <el-button :icon="Refresh" :disabled="busy" @click="run(load)"
          >刷新设备</el-button
        >
      </div>
    </header>

    <template v-if="state">
      <div class="ht-metrics">
        <div class="ht-metric">
          <span class="ht-metric-label">已登记设备</span>
          <strong class="ht-metric-value">{{ state.devices.length }}</strong>
        </div>
        <div class="ht-metric ht-metric-ok">
          <span class="ht-metric-label">当前启用</span>
          <strong class="ht-metric-value">{{ enabledCount }}</strong>
        </div>
        <div class="ht-metric ht-metric-warn">
          <span class="ht-metric-label">已禁用</span>
          <strong class="ht-metric-value">{{ disabledCount }}</strong>
        </div>
        <div class="ht-metric">
          <span class="ht-metric-label">离线宽限期</span>
          <strong class="ht-metric-value">{{ state.graceDays }} 天</strong>
        </div>
      </div>

      <!-- 接入策略卡片 -->
      <div class="ht-card">
        <div class="ht-card-head">
          <div>
            <h2 class="ht-card-title">接入策略</h2>
            <p class="ht-card-subtitle">
              上限留空表示不限，填 0 暂停新设备接入。宽限期在电视下次成功获取配置后生效。
            </p>
          </div>
        </div>
        <form class="policy-form" @submit.prevent="save">
          <label class="ht-field">
            <span class="ht-field-label">接入上限</span>
            <input
              v-model.number="state.limit"
              :disabled="busy"
              type="number"
              min="0"
              max="1000000"
              placeholder="不限"
              class="ht-input policy-input"
            />
          </label>
          <label class="ht-field">
            <span class="ht-field-label">离线宽限期（天）</span>
            <input
              v-model.number="state.graceDays"
              :disabled="busy"
              type="number"
              min="1"
              max="3650"
              required
              class="ht-input policy-input"
            />
          </label>
          <el-button type="primary" :disabled="busy" native-type="submit"
            >保存设备策略</el-button
          >
        </form>
      </div>

      <!-- 设备列表卡片 -->
      <div class="ht-card">
        <div class="ht-card-head">
          <div>
            <h2 class="ht-card-title">已登记设备列表</h2>
            <p class="ht-card-subtitle">
              已登记 {{ state.devices.length }} 台，含已禁用设备。
            </p>
          </div>
        </div>

        <div v-if="!state.devices.length" class="ht-empty">
          暂无已登记设备。电视端连接 HTTPS 配置入口后会自动完成匿名登记。
        </div>

        <div v-else class="device-list">
          <div
            v-for="device in state.devices"
            :key="device.deviceId"
            class="device"
          >
            <div class="device-main">
              <span class="device-id ht-mono">{{ device.deviceId }}</span>
              <span
                class="ht-pill"
                :class="device.enabled ? 'ht-pill-ok' : 'ht-pill-danger'"
              >
                {{ device.enabled ? "已启用" : "已禁用" }}
              </span>
            </div>
            <div class="device-actions">
              <select
                class="ht-select group-select"
                :disabled="busy"
                :value="device.groupId ?? ''"
                aria-label="所属家庭分组"
                @change="
                  changeGroup(
                    device,
                    ($event.target as HTMLSelectElement).value,
                  )
                "
              >
                <option value="">全局默认组</option>
                <option
                  v-for="group in groups"
                  :key="group.groupId"
                  :value="group.groupId"
                >
                  {{ group.name }}
                </option>
              </select>
              <el-button
                :disabled="busy"
                :type="device.enabled ? 'danger' : 'primary'"
                plain
                @click="toggle(device)"
                >{{ device.enabled ? "禁用" : "启用" }}</el-button
              >
            </div>
          </div>
        </div>
      </div>
    </template>
  </section>
</template>

<style scoped>
.policy-form {
  display: flex;
  align-items: flex-end;
  flex-wrap: wrap;
  gap: 16px;
}

.policy-input {
  width: 180px;
}

.device-list {
  display: grid;
}

.device {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 14px;
  padding: 14px 10px;
  border-top: 1px solid var(--ht-border);
  border-radius: var(--ht-radius-sm);
}

.device:first-child {
  border-top: 0;
}

.device:hover {
  background: var(--ht-surface-subtle);
}

.device-main {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  min-width: 0;
  flex: 1 1 220px;
}

.device-id {
  color: var(--ht-text);
  font-weight: 600;
}

.device-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.group-select {
  width: 175px;
}
</style>
