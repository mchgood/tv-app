<script setup lang="ts">
import { ref, watch } from "vue";
import { ElButton, ElCheckbox, ElInput, ElMessage } from "element-plus";
import { request, type Channel, type Draft } from "./api";

interface Feed {
  source: string;
  active: boolean;
  runs: number;
  error: string;
}
interface Preview {
  digest: string;
  duplicates: number;
  channels: Channel[];
}
const props = defineProps<{
  version: number;
  busy: boolean;
  run: (action: () => Promise<void>) => Promise<void>;
}>();
const emit = defineEmits<{ saved: [draft: Draft] }>();
const feeds = ref<Feed[]>([]);
const source = ref("");
const text = ref("");
const preview = ref<Preview>();
const confirmed = ref(false);
const api = "subscriptions";
function clear() {
  preview.value = undefined;
  confirmed.value = false;
}
watch([source, text, () => props.version], clear);
function body() {
  return {
    version: props.version,
    ...(source.value ? { source: source.value } : { text: text.value }),
  };
}
async function load() {
  feeds.value = await request(api);
}
async function inspect() {
  clear();
  preview.value = await request(api + "/preview", "POST", body());
}
async function apply() {
  const draft = await request<Draft>(api + "/apply", "POST", {
    ...body(),
    digest: preview.value!.digest,
    public: confirmed.value,
  });
  clear();
  text.value = "";
  emit("saved", draft);
  ElMessage.success("已导入草稿，发布后电视生效");
  await load();
}
async function refresh() {
  feeds.value = await request(api + "/refresh", "POST");
  emit("saved", await request<Draft>("channels"));
  clear();
}
</script>
<template>
  <details
    id="section-subscriptions"
    @toggle="($event.target as HTMLDetailsElement).open && run(load)"
  >
    <summary>订阅导入与刷新</summary>
    <div class="import">
      <p>
        仅导入获准公开的频道和台标。外部订阅确认后每小时更新草稿，发布后电视生效。
      </p>
      <select
        v-if="feeds.length"
        v-model="source"
        aria-label="导入方式"
        :disabled="busy"
      >
        <option value="">粘贴内容（单次导入）</option>
        <option v-for="f in feeds" :key="f.source" :value="f.source">
          {{ f.source }}
        </option>
      </select>
      <el-input
        v-if="!source"
        v-model="text"
        :disabled="busy"
        type="textarea"
        :rows="4"
        placeholder="粘贴 M3U、TXT 或 JSON"
      />
      <div>
        <el-button
          :disabled="busy || (!source && !text.trim())"
          @click="run(inspect)"
          >预览订阅</el-button
        >
      </div>
      <template v-if="preview">
        <strong>合并 {{ preview.duplicates }} 条重复项</strong>
        <ul>
          <li v-for="c in preview.channels" :key="c.id">
            {{ c.name }} · {{ c.group }} · {{ 1 + (c.backups?.length || 0) }} 线
            · {{ c.logo || "无台标" }}
            <small v-for="url in [c.url, ...(c.backups || [])]" :key="url">{{
              url
            }}</small>
          </li>
        </ul>
        <el-checkbox v-model="confirmed" :disabled="busy"
          >确认订阅内容可公开</el-checkbox
        >
        <div>
          <el-button
            type="primary"
            :disabled="busy || !confirmed"
            @click="run(apply)"
            >导入草稿</el-button
          >
        </div>
      </template>
      <template v-if="feeds.some((f) => f.active)">
        <div v-for="f in feeds.filter((f) => f.active)" :key="f.source">
          {{ f.source }} · 已刷新 {{ f.runs }} 次 ·
          <span :class="{ error: f.error }">{{ f.error || "正常" }}</span>
        </div>
        <div>
          <el-button :disabled="busy" @click="run(refresh)"
            >立即刷新订阅</el-button
          >
        </div>
      </template>
    </div>
  </details>
</template>
<style scoped>
details {
  margin: 16px 0;
}
summary {
  cursor: pointer;
  color: #2762a9;
}
.import {
  display: grid;
  gap: 10px;
  grid-template-columns: minmax(0, 1fr);
  overflow-wrap: anywhere;
}
select {
  padding: 8px;
}
ul {
  max-height: 260px;
  overflow: auto;
  padding: 12px 24px;
  background: white;
  margin: 0;
}
small {
  display: block;
}
.error {
  color: #ad2828;
}
</style>
