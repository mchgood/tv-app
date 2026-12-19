<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import {
  ElButton,
  ElCheckbox,
  ElDialog,
  ElInput,
  ElInputNumber,
  ElMessage,
  ElMessageBox,
} from "element-plus";
import { Plus } from "@element-plus/icons-vue";
import {
  authenticated,
  request,
  type Channel,
  type DeviceGroup,
  type FeatureOverrides,
  type GroupChannel,
  type GroupOverrides,
} from "./api";

type FeatureKey = keyof FeatureOverrides;
type TriState = "inherit" | "on" | "off";

interface EditableChannel {
  id: string;
  name: string;
  url: string;
  group: string;
  number?: number;
  backupsText: string;
}

const FEATURE_META: { key: FeatureKey; label: string }[] = [
  { key: "elder", label: "长辈模式" },
  { key: "favoritesOnly", label: "只看收藏" },
  { key: "movies", label: "电影入口" },
  { key: "series", label: "电视剧入口" },
  { key: "search", label: "影视搜索" },
];

const props = defineProps<{
  globalChannels: Channel[];
}>();

const emit = defineEmits<{
  (e: "expired"): void;
  (e: "changed", groups: DeviceGroup[]): void;
  (e: "deleted"): void;
}>();

const groups = ref<DeviceGroup[]>([]);
const busy = ref(false);
const editing = ref(false);
const editingGroupId = ref<string | null>(null);
const groupName = ref("");
const overrideChannels = ref(false);
const channelRows = ref<EditableChannel[]>([]);
const defaultChannelId = ref("");
const featureStates = ref<Record<FeatureKey, TriState>>({
  elder: "inherit",
  favoritesOnly: "inherit",
  movies: "inherit",
  series: "inherit",
  search: "inherit",
});

function randomHexId() {
  return Array.from(crypto.getRandomValues(new Uint8Array(8)), (n) =>
    n.toString(16).padStart(2, "0"),
  ).join("");
}

function emptyChannelRow(): EditableChannel {
  return {
    id: "grp-" + randomHexId(),
    name: "",
    url: "",
    group: "直播",
    number: undefined,
    backupsText: "",
  };
}

const candidateChannels = computed(() =>
  overrideChannels.value
    ? channelRows.value.map((row) => ({
        id: row.id,
        name: row.name || "未命名频道",
      }))
    : props.globalChannels.map((c) => ({ id: c.id, name: c.name })),
);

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
        : "无法连接分组服务",
    );
  } finally {
    busy.value = false;
  }
}

async function load() {
  const result = await request<{ groups: DeviceGroup[] }>("groups");
  groups.value = result.groups;
  emit("changed", groups.value);
}

function openCreate() {
  editingGroupId.value = null;
  groupName.value = "";
  overrideChannels.value = false;
  channelRows.value = [];
  defaultChannelId.value = "";
  featureStates.value = {
    elder: "inherit",
    favoritesOnly: "inherit",
    movies: "inherit",
    series: "inherit",
    search: "inherit",
  };
  editing.value = true;
}

function openEdit(group: DeviceGroup) {
  editingGroupId.value = group.groupId;
  groupName.value = group.name;
  const ov = group.overrides ?? {};
  overrideChannels.value = Boolean(ov.channels && ov.channels.length > 0);
  channelRows.value = (ov.channels ?? []).map((ch) => ({
    id: ch.id,
    name: ch.name,
    url: ch.url,
    group: ch.group || "直播",
    number: ch.number,
    backupsText: (ch.backups ?? []).join("\n"),
  }));
  defaultChannelId.value = ov.defaultChannelId ?? "";
  const feats = ov.features ?? {};
  featureStates.value = {
    elder: toTriState(feats.elder),
    favoritesOnly: toTriState(feats.favoritesOnly),
    movies: toTriState(feats.movies),
    series: toTriState(feats.series),
    search: toTriState(feats.search),
  };
  editing.value = true;
}

function toTriState(value: boolean | null | undefined): TriState {
  if (value === true) return "on";
  if (value === false) return "off";
  return "inherit";
}

function toggleOverrideChannels(checked: boolean) {
  if (checked && channelRows.value.length === 0) {
    if (props.globalChannels.length > 0) {
      channelRows.value = props.globalChannels.map((c) => ({
        id: c.id,
        name: c.name,
        url: c.url,
        group: c.group || "直播",
        number: c.number,
        backupsText: (c.backups ?? []).join("\n"),
      }));
    } else {
      channelRows.value = [emptyChannelRow()];
    }
  }
}

function addChannelRow() {
  channelRows.value.push(emptyChannelRow());
}

function removeChannelRow(index: number) {
  const removed = channelRows.value.splice(index, 1)[0];
  if (removed && defaultChannelId.value === removed.id) {
    defaultChannelId.value = "";
  }
}

function buildOverrides(): GroupOverrides {
  const overrides: GroupOverrides = {};
  if (overrideChannels.value) {
    const mapped: GroupChannel[] = channelRows.value.map((row) => {
      const backups = row.backupsText
        .split("\n")
        .map((item) => item.trim())
        .filter(Boolean);
      const item: GroupChannel = {
        id: row.id.trim(),
        name: row.name.trim(),
        url: row.url.trim(),
        group: row.group.trim() || "直播",
      };
      if (row.number != null) item.number = row.number;
      if (backups.length) item.backups = backups;
      return item;
    });
    overrides.channels = mapped;
  }
  if (defaultChannelId.value) {
    overrides.defaultChannelId = defaultChannelId.value;
  }
  const features: FeatureOverrides = {};
  for (const { key } of FEATURE_META) {
    const state = featureStates.value[key];
    if (state === "on") features[key] = true;
    if (state === "off") features[key] = false;
  }
  if (Object.keys(features).length > 0) {
    overrides.features = features;
  }
  return overrides;
}

function submitGroup() {
  run(async () => {
    const payload = {
      name: groupName.value.trim(),
      overrides: buildOverrides(),
    };
    if (editingGroupId.value) {
      await request("groups/" + editingGroupId.value, "PUT", payload);
      ElMessage.success("分组配置已更新");
    } else {
      await request("groups", "POST", payload);
      ElMessage.success("已新建家庭分组");
    }
    editing.value = false;
    await load();
  });
}

function removeGroup(group: DeviceGroup) {
  run(async () => {
    await ElMessageBox.confirm(
      `删除家庭分组「${group.name}」？组内设备将自动回到全局默认组。`,
      "删除分组",
      { confirmButtonText: "确认删除", cancelButtonText: "取消" },
    );
    await request("groups/" + group.groupId, "DELETE");
    ElMessage.success("分组已删除，组内设备已回到全局默认组");
    await load();
    emit("deleted");
  });
}

function summarize(group: DeviceGroup): string {
  const parts: string[] = [];
  const ov = group.overrides ?? {};
  if (ov.channels?.length) {
    parts.push(`专属频道 ${ov.channels.length} 台`);
  } else {
    parts.push("频道继承全局");
  }
  if (ov.defaultChannelId) {
    const pool = ov.channels?.length ? ov.channels : props.globalChannels;
    const hit = pool.find((c) => c.id === ov.defaultChannelId);
    parts.push("默认台：" + (hit ? hit.name : ov.defaultChannelId));
  } else {
    parts.push("默认台继承全局");
  }
  const feats = ov.features ?? {};
  const labels = FEATURE_META.filter(({ key }) => feats[key] != null).map(
    ({ key, label }) => `${label}${feats[key] ? "开" : "关"}`,
  );
  if (labels.length) {
    parts.push("开关：" + labels.join("、"));
  }
  return parts.join(" · ");
}

defineExpose({ reload: () => run(load) });

onMounted(() => run(load));
</script>

<template>
  <section class="groups-section">
    <header>
      <div>
        <h2>家庭分组</h2>
        <small>未覆盖项自动继承全局已发布配置，分组专属线路不会写入公开配置</small>
      </div>
      <div class="actions">
        <el-button :disabled="busy" @click="run(load)">刷新分组</el-button>
        <el-button type="primary" :icon="Plus" :disabled="busy" @click="openCreate"
          >新建分组</el-button
        >
      </div>
    </header>

    <p v-if="!groups.length">
      尚未创建家庭分组。新登记设备默认使用全局配置，可按家庭创建分组覆盖默认台、播放源与功能开关。
    </p>

    <div v-for="group in groups" :key="group.groupId" class="group-row">
      <div class="group-info">
        <div class="group-title">
          <strong>{{ group.name }}</strong>
          <mark>{{ group.deviceCount }} 台设备</mark>
        </div>
        <small>{{ summarize(group) }}</small>
      </div>
      <div class="group-ops">
        <el-button :disabled="busy" link type="primary" @click="openEdit(group)"
          >编辑配置</el-button
        >
        <el-button :disabled="busy" link type="danger" @click="removeGroup(group)"
          >删除</el-button
        >
      </div>
    </div>

    <el-dialog
      v-model="editing"
      :title="editingGroupId ? '编辑家庭分组' : '新建家庭分组'"
      width="min(560px, 94vw)"
    >
      <form class="group-form" @submit.prevent="submitGroup">
        <label class="field">
          <span>分组名称</span>
          <el-input
            v-model.trim="groupName"
            maxlength="64"
            placeholder="例如：父母家、客厅电视"
          />
        </label>

        <div class="block">
          <el-checkbox
            v-model="overrideChannels"
            @change="(val) => toggleOverrideChannels(Boolean(val))"
            >覆盖频道列表与播放源（支持家庭受限/内网地址）</el-checkbox
          >
          <div v-if="overrideChannels" class="channel-editor">
            <div
              v-for="(row, idx) in channelRows"
              :key="row.id"
              class="channel-card"
            >
              <div class="channel-card-head">
                <strong>分组频道 #{{ idx + 1 }}</strong>
                <el-button
                  link
                  type="danger"
                  :disabled="channelRows.length <= 1"
                  @click="removeChannelRow(idx)"
                  >移除</el-button
                >
              </div>
              <el-input
                v-model.trim="row.name"
                maxlength="64"
                placeholder="频道名称"
              />
              <el-input
                v-model.trim="row.url"
                placeholder="首选播放地址（支持 HTTP/HTTPS/RTSP/UDP/RTP）"
              />
              <div class="channel-meta">
                <el-input v-model.trim="row.group" placeholder="分类" />
                <el-input-number
                  v-model="row.number"
                  :min="1"
                  :max="9999"
                  :precision="0"
                  placeholder="频道号"
                />
              </div>
              <el-input
                v-model="row.backupsText"
                type="textarea"
                :rows="2"
                placeholder="备用线路，每行一条（可选）"
              />
            </div>
            <el-button :disabled="busy" @click="addChannelRow"
              >添加一条分组频道</el-button
            >
          </div>
        </div>

        <label class="field">
          <span>覆盖默认频道</span>
          <select v-model="defaultChannelId" class="native-select">
            <option value="">继承全局默认频道</option>
            <option
              v-for="ch in candidateChannels"
              :key="ch.id"
              :value="ch.id"
            >
              {{ ch.name }}
            </option>
          </select>
        </label>

        <div class="block">
          <span class="block-title">功能开关覆盖（未修改项继承全局）</span>
          <div class="features-grid">
            <label
              v-for="item in FEATURE_META"
              :key="item.key"
              class="feature-item"
            >
              <span>{{ item.label }}</span>
              <select v-model="featureStates[item.key]" class="native-select">
                <option value="inherit">继承全局</option>
                <option value="on">开启</option>
                <option value="off">关闭</option>
              </select>
            </label>
          </div>
        </div>

        <div class="dialog-footer">
          <el-button @click="editing = false">取消</el-button>
          <el-button
            type="primary"
            native-type="submit"
            :loading="busy"
            :disabled="!groupName.trim()"
            >保存分组</el-button
          >
        </div>
      </form>
    </el-dialog>
  </section>
</template>

<style scoped>
.groups-section {
  margin-top: 20px;
}
.actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.group-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  padding: 14px 0;
  border-top: 1px solid #edf0f6;
}
.group-info {
  display: grid;
  gap: 4px;
  min-width: 0;
  flex: 1 1 220px;
}
.group-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.group-ops {
  display: flex;
  align-items: center;
  gap: 8px;
}
.group-form {
  display: grid;
  gap: 16px;
}
.field,
.block {
  display: grid;
  gap: 8px;
}
.block-title {
  font-weight: 600;
  color: #182337;
}
.native-select {
  width: 100%;
  max-width: 100%;
  padding: 8px 10px;
  border: 1px solid #c0c7d5;
  border-radius: 4px;
  background: white;
  font: inherit;
  color: #182337;
}
.channel-editor {
  display: grid;
  gap: 12px;
}
.channel-card {
  display: grid;
  gap: 10px;
  padding: 12px;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #f8fafc;
}
.channel-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.channel-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.channel-meta > * {
  flex: 1 1 120px;
}
.features-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(150px, 1fr));
  gap: 10px;
}
.feature-item {
  display: grid;
  gap: 6px;
  font-size: 13px;
}
.dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
}
</style>
