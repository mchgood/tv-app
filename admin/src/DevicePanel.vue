<script setup lang="ts">
import { ref, onMounted } from "vue";
import { ElButton, ElMessageBox, ElMessage } from "element-plus";
import { request, authenticated, type DeviceGroup, type DeviceItem } from "./api";
type Policy = { limit: number | null; graceDays: number; devices: DeviceItem[] };
const props = defineProps<{
  groups: DeviceGroup[];
}>();
const emit = defineEmits(["expired", "moved", "changed"]);
const state = ref<Policy>();
const busy = ref(false);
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
      currentPin: props.groups.find(g => g.groupId === device.groupId)?.overrides.family?.pinRequired
        ? (await ElMessageBox.prompt("请输入原分组家庭 PIN", "移出分组", { inputType: "password" })).value : undefined,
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
  <section id="section-devices" class="device-section">
    <header>
      <h2>设备管理</h2>
      <el-button :disabled="busy" @click="run(load)">刷新设备</el-button>
    </header>
    <template v-if="state">
      <form @submit.prevent="save">
        <label
          >接入上限<input
            v-model.number="state.limit"
            :disabled="busy"
            type="number"
            min="0"
            max="1000000"
            placeholder="不限"
        /></label>
        <label
          >离线宽限期（天）<input
            v-model.number="state.graceDays"
            :disabled="busy"
            type="number"
            min="1"
            max="3650"
            required
        /></label>
        <el-button type="primary" :disabled="busy" native-type="submit"
          >保存设备策略</el-button
        >
      </form>
      <p>
        已登记 {{ state.devices.length }} 台，含已禁用设备。上限留空表示不限，填
        0 暂停新接入。宽限期在电视下次成功获取配置后生效。
      </p>
      <div
        v-for="device in state.devices"
        :key="device.deviceId"
        class="device"
      >
        <span class="device-id">{{ device.deviceId }}</span>
        <div class="device-actions">
          <select
            class="group-select"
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
    </template>
  </section>
</template>
<style scoped>
.device-section {
  margin-top: 20px;
}
form,
.device {
  display: flex;
  align-items: end;
  flex-wrap: wrap;
  gap: 16px;
}
label {
  display: grid;
  gap: 6px;
}
input,
.group-select {
  width: 165px;
  max-width: 100%;
  padding: 8px;
  border: 1px solid #c0c7d5;
  border-radius: 4px;
  background: white;
  font: inherit;
}
.device {
  align-items: center;
  justify-content: space-between;
  padding: 14px 0;
  border-top: 1px solid #edf0f6;
  overflow-wrap: anywhere;
}
.device-id {
  min-width: 0;
  flex: 1 1 200px;
}
.device-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}
</style>
