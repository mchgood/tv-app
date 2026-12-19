<script setup lang="ts">
import { computed, ref, onMounted, onUnmounted } from "vue";
import { ElButton, ElInput, ElMessageBox } from "element-plus";
import { request } from "./api";
type Item = {
  name: string;
  url: string;
  kind: "cms" | "live";
  ms: number | null;
  approved: boolean;
};
type Feed = {
  name: string;
  url: string;
  error: string;
  checked: number;
  children?: number;
  resolved?: number;
  items?: Item[];
};
type Status = { refreshing: boolean; feeds: Feed[] };
defineProps<{
  busy: boolean;
  run: (action: () => Promise<void>) => Promise<void>;
}>();
defineEmits<{ preview: [items: Item[]] }>();
const status = ref<Status>({ refreshing: false, feeds: [] }),
  name = ref(""),
  url = ref(""),
  error = ref(false);
const active = computed(() => [
  ...new Map(
    status.value.feeds
      .flatMap((f) => (f.error ? [] : (f.items ?? [])))
      .filter(
        (x) => x.kind === "cms" && x.approved && x.ms !== null && x.ms >= 0,
      )
      .map((x) => [x.url.replace(/\/+$/, ""), x]),
  ).values(),
]);
let timer: number | undefined,
  disposed = false;
async function load() {
  window.clearTimeout(timer);
  try {
    status.value = await request("source-feeds");
    error.value = false;
  } catch {
    error.value = true;
  }
  if (!disposed && status.value.refreshing)
    timer = window.setTimeout(load, 4000);
}
async function refresh() {
  await request("source-feeds/refresh", "POST");
  await load();
}
async function add() {
  await request("source-feeds", "POST", [{ name: name.value, url: url.value }]);
  name.value = url.value = "";
  await refresh();
}
async function remove(f: Feed) {
  await ElMessageBox.confirm(
    "移除订阅「" + f.name + "」？已导入片库不变。",
    "移除订阅",
  );
  await request("source-feeds/remove", "POST", { name: f.name, url: f.url });
  await load();
}
onMounted(load);
onUnmounted(() => {
  disposed = true;
  window.clearTimeout(timer);
});
</script>
<template>
  <div class="feeds">
    <div class="tools">
      <strong>订阅源 · {{ status.feeds.length }}</strong>
      <el-button :disabled="busy || status.refreshing" @click="run(refresh)">{{
        status.refreshing ? "刷新中…" : "刷新订阅"
      }}</el-button>
      <el-button
        :disabled="busy || !active.length || status.refreshing"
        @click="$emit('preview', active)"
        >预览可用片库（{{ active.length }}）</el-button
      >
    </div>
    <p>
      每 6
      小时更新。耗时为服务器读取接口的时间。仅预览已获准且检测通过的点播源，发布前请核对草稿。
    </p>
    <p v-if="error">读取失败，<button @click="load">重试</button></p>
    <details v-for="f in status.feeds" :key="f.url">
      <summary>
        {{ f.name }} ·
        {{
          f.error ||
          (f.checked
            ? "点播 " +
              (f.items ?? []).filter((x) => x.kind === "cms").length +
              " · 直播 " +
              (f.items ?? []).filter((x) => x.kind === "live").length
            : "待刷新")
        }}
        <small v-if="f.children"
          >子仓 {{ f.resolved }} / {{ f.children }}</small
        >
      </summary>
      <div>
        {{ f.url }}
        <el-button
          link
          type="danger"
          :disabled="busy || status.refreshing"
          @click="run(() => remove(f))"
          >移除订阅</el-button
        >
      </div>
      <small v-if="f.checked"
        >上次检查 {{ new Date(f.checked * 1000).toLocaleString() }}
        {{ f.error && f.items ? " · 以下为上次结果" : "" }}</small
      >
      <div v-for="x in f.items" :key="x.kind + x.url" class="entry">
        {{ x.kind === "cms" ? "点播" : "直播" }} · {{ x.name }} ·
        {{ x.ms === null ? "未测" : x.ms < 0 ? "检测失败" : x.ms + " ms" }}
        {{ x.approved ? "" : "· 未批准发布" }}<br />{{ x.url }}
      </div>
    </details>
    <details>
      <summary>添加订阅</summary>
      <el-input v-model.trim="name" placeholder="订阅名称" maxlength="64" />
      <el-input
        v-model.trim="url"
        placeholder="公开订阅地址（不含凭据和查询参数）"
      />
      <el-button
        :disabled="busy || status.refreshing || !name || !url"
        @click="run(add)"
        >登记并刷新</el-button
      >
    </details>
  </div>
</template>
<style scoped>
.feeds {
  margin: 12px 0 22px;
  overflow-wrap: anywhere;
}
.tools {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.tools .el-button {
  margin: 0;
}
details {
  padding: 9px 0;
  border-bottom: 1px solid #e6ebf3;
}
summary {
  cursor: pointer;
  line-height: 1.6;
}
p,
small,
.entry {
  font-size: 13px;
  color: #53657c;
}
.entry {
  padding: 6px 12px;
}
</style>
