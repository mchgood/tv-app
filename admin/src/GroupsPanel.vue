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
import { Plus, Refresh } from "@element-plus/icons-vue";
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

const allBlockableChannels = computed(() => [
  ...new Map(
    [...props.globalChannels, ...candidateChannels.value].map(
      (c) => [c.id, c] as const,
    ),
  ).values(),
]);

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

const channelsBlocked = ref<string[]>([]);
const categories = ref("");
const keywords = ref("");
const currentPin = ref("");
const newPin = ref("");
const protectedGroup = ref(false);
const clearPin = ref(false);

function resetFamily(group?: DeviceGroup) {
  const family = group?.overrides.family;
  channelsBlocked.value = [...(family?.blockedChannels ?? [])];
  categories.value = family?.blockedCategories?.join("\n") ?? "";
  keywords.value = family?.blockedKeywords?.join("\n") ?? "";
  protectedGroup.value = !!family?.pinRequired;
  clearPin.value = false;
  currentPin.value = newPin.value = "";
}

function terms(text: string) {
  return text
    .split(/[,，\n]/)
    .map((t) => t.trim())
    .filter(Boolean);
}

function openCreate() {
  resetFamily();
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
  resetFamily(group);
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
  overrides.family = {
    blockedChannels: channelsBlocked.value,
    blockedCategories: terms(categories.value),
    blockedKeywords: terms(keywords.value),
    pinRequired: !clearPin.value && (protectedGroup.value || !!newPin.value),
    newPin: clearPin.value ? undefined : newPin.value || undefined,
  };
  return overrides;
}

function submitGroup() {
  run(async () => {
    const payload = {
      name: groupName.value.trim(),
      overrides: buildOverrides(),
      currentPin: currentPin.value || undefined,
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
    const pin = group.overrides.family?.pinRequired
      ? (
          await ElMessageBox.prompt("输入当前家庭 PIN", "删除分组", {
            inputType: "password",
          })
        ).value
      : undefined;
    await request("groups/" + group.groupId, "DELETE", { currentPin: pin });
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
  <section id="section-groups" class="ht-page">
    <header class="ht-page-header">
      <div>
        <h1 class="ht-page-title">家庭分组</h1>
        <p class="ht-page-desc">
          按不同房间或家庭成员定制默认频道、专属播放源、功能开关与家长 PIN 限制；未覆盖项自动继承全局配置。
        </p>
      </div>
      <div class="ht-page-actions">
        <el-button :icon="Refresh" :disabled="busy" @click="run(load)"
          >刷新分组</el-button
        >
        <el-button
          type="primary"
          :icon="Plus"
          :disabled="busy"
          @click="openCreate"
          >新建分组</el-button
        >
      </div>
    </header>

    <p class="ht-banner ht-banner-info">
      分组专属线路与家庭限制仅下发给受限鉴权设备，绝不会写入公开配置 `/config.json`。
    </p>

    <div class="ht-card">
      <div v-if="!groups.length" class="ht-empty">
        尚未创建家庭分组。新登记设备默认使用全局配置，点击右上角「新建分组」开始按家庭定制。
      </div>

      <div v-else class="group-list">
        <div v-for="group in groups" :key="group.groupId" class="group-row">
          <div class="group-info">
            <div class="group-title">
              <strong>{{ group.name }}</strong>
              <span class="ht-pill ht-pill-primary"
                >{{ group.deviceCount }} 台设备</span
              >
              <span
                v-if="group.overrides.family?.pinRequired"
                class="ht-pill ht-pill-indigo"
                >已设 PIN</span
              >
            </div>
            <small class="group-summary">{{ summarize(group) }}</small>
          </div>
          <div class="group-ops">
            <el-button
              :disabled="busy"
              link
              type="primary"
              @click="openEdit(group)"
              >编辑配置</el-button
            >
            <el-button
              :disabled="busy"
              link
              type="danger"
              @click="removeGroup(group)"
              >删除</el-button
            >
          </div>
        </div>
      </div>
    </div>

    <el-dialog
      v-model="editing"
      @closed="resetFamily()"
      :title="editingGroupId ? '编辑家庭分组' : '新建家庭分组'"
      width="min(600px, 94vw)"
    >
      <form class="ht-dialog-form group-form" @submit.prevent="submitGroup">
        <label class="ht-field">
          <span class="ht-field-label">分组名称</span>
          <el-input
            v-model.trim="groupName"
            maxlength="64"
            placeholder="例如：父母家、客厅电视"
          />
        </label>

        <div class="form-block">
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

        <label class="ht-field">
          <span class="ht-field-label">覆盖默认频道</span>
          <select v-model="defaultChannelId" class="ht-select">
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

        <div class="form-block">
          <span class="block-title">功能开关覆盖（未修改项继承全局）</span>
          <div class="features-grid">
            <label
              v-for="item in FEATURE_META"
              :key="item.key"
              class="ht-field"
            >
              <span class="ht-field-hint">{{ item.label }}</span>
              <select v-model="featureStates[item.key]" class="ht-select">
                <option value="inherit">继承全局</option>
                <option value="on">开启</option>
                <option value="off">关闭</option>
              </select>
            </label>
          </div>
        </div>

        <div class="form-block">
          <span class="block-title">家庭限制 · 默认过滤成人内容</span>
          <span class="ht-field-hint">禁止观看的频道（含公开回退频道）</span>
          <div v-if="allBlockableChannels.length" class="blocked-channels">
            <el-checkbox
              v-for="ch in allBlockableChannels"
              :key="ch.id"
              :model-value="channelsBlocked.includes(ch.id)"
              @change="
                (v) =>
                  (channelsBlocked = v
                    ? [...channelsBlocked, ch.id]
                    : channelsBlocked.filter((id) => id !== ch.id))
              "
              >{{ ch.name }}</el-checkbox
            >
          </div>
          <el-input
            v-model="categories"
            type="textarea"
            :rows="2"
            placeholder="禁止的影视分类，每行一个；启用后隐藏无分类内容"
          />
          <el-input
            v-model="keywords"
            type="textarea"
            :rows="2"
            placeholder="禁止的影视关键词，每行一个"
          />
          <el-input
            v-if="protectedGroup"
            v-model="currentPin"
            type="password"
            autocomplete="off"
            placeholder="当前家庭 PIN（修改必填）"
          />
          <el-checkbox v-if="protectedGroup" v-model="clearPin"
            >取消 PIN 保护</el-checkbox
          >
          <el-input
            v-if="!clearPin"
            v-model="newPin"
            type="password"
            autocomplete="new-password"
            placeholder="新 PIN，4 至 8 位数字，留空不变"
          />
        </div>

        <div class="ht-dialog-footer">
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
.group-list {
  display: grid;
}

.group-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  padding: 15px 10px;
  border-top: 1px solid var(--ht-border);
  border-radius: var(--ht-radius-sm);
}

.group-row:first-child {
  border-top: 0;
}

.group-row:hover {
  background: var(--ht-surface-subtle);
}

.group-info {
  display: grid;
  gap: 5px;
  min-width: 0;
  flex: 1 1 240px;
}

.group-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.group-title strong {
  font-size: 15px;
  color: var(--ht-text);
}

.group-summary {
  font-size: 13px;
  color: var(--ht-text-muted);
}

.group-ops {
  display: flex;
  align-items: center;
  gap: 8px;
}

.group-form {
  max-height: 72vh;
  overflow-y: auto;
  padding-right: 4px;
}

.form-block {
  display: grid;
  gap: 10px;
  padding: 14px;
  border-radius: var(--ht-radius-md);
  border: 1px solid var(--ht-border);
  background: var(--ht-surface-subtle);
}

.block-title {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--ht-text);
}

.channel-editor {
  display: grid;
  gap: 10px;
}

.channel-card {
  display: grid;
  gap: 10px;
  padding: 12px;
  border: 1px solid var(--ht-border);
  border-radius: var(--ht-radius-sm);
  background: var(--ht-surface);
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

.blocked-channels {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 14px;
  max-height: 150px;
  overflow-y: auto;
  padding: 8px 10px;
  background: var(--ht-surface);
  border: 1px solid var(--ht-border);
  border-radius: var(--ht-radius-sm);
}
</style>
