<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from "vue";
import { ElButton, ElInput, ElMessageBox } from "element-plus";
import { Plus, Refresh, View } from "@element-plus/icons-vue";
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

const status = ref<Status>({ refreshing: false, feeds: [] });
const name = ref("");
const url = ref("");
const error = ref(false);
const showAdd = ref(false);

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

let timer: number | undefined;
let disposed = false;

async function load() {
  window.clearTimeout(timer);
  try {
    status.value = await request("source-feeds");
    error.value = false;
  } catch {
    error.value = true;
  }
  if (!disposed && status.value.refreshing) {
    timer = window.setTimeout(load, 4000);
  }
}

async function refresh() {
  await request("source-feeds/refresh", "POST");
  await load();
}

async function add() {
  await request("source-feeds", "POST", [{ name: name.value, url: url.value }]);
  name.value = url.value = "";
  showAdd.value = false;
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
  <div class="ht-card feeds-card">
    <div class="ht-card-head">
      <div>
        <h2 class="ht-card-title">
          订阅源 · {{ status.feeds.length }}
        </h2>
        <p class="ht-card-subtitle">
          每 6 小时自动解析单仓与多仓并测速；耗时为服务器读取时间。仅预览已获准且检测通过的点播源。
        </p>
      </div>
      <div class="tools">
        <el-button
          :icon="Plus"
          :disabled="busy || status.refreshing"
          @click="showAdd = !showAdd"
          >添加订阅</el-button
        >
        <el-button
          :icon="Refresh"
          :disabled="busy || status.refreshing"
          @click="run(refresh)"
          >{{ status.refreshing ? "刷新中…" : "刷新订阅" }}</el-button
        >
        <el-button
          type="primary"
          plain
          :icon="View"
          :disabled="busy || !active.length || status.refreshing"
          @click="$emit('preview', active)"
          >预览可用片库（{{ active.length }}）</el-button
        >
      </div>
    </div>

    <div v-if="showAdd" class="add-box">
      <div class="add-grid">
        <el-input v-model.trim="name" placeholder="订阅名称" maxlength="64" />
        <el-input
          v-model.trim="url"
          placeholder="公开订阅地址（不含凭据和查询参数）"
        />
        <el-button
          type="primary"
          :disabled="busy || status.refreshing || !name || !url"
          @click="run(add)"
          >登记并刷新</el-button
        >
      </div>
    </div>

    <p v-if="error" class="ht-banner ht-banner-danger">
      读取订阅源失败，
      <el-button link type="danger" @click="load">点击重试</el-button>
    </p>

    <div v-if="!status.feeds.length && !error" class="ht-empty">
      尚未登记多仓或单仓订阅源，可点击右上角「添加订阅」接入。
    </div>

    <div v-else class="feed-accordion">
      <details v-for="f in status.feeds" :key="f.url" class="feed-item">
        <summary class="feed-summary">
          <div class="feed-left">
            <strong>{{ f.name }}</strong>
            <span
              class="ht-pill"
              :class="
                f.error
                  ? 'ht-pill-danger'
                  : f.checked
                    ? 'ht-pill-ok'
                    : 'ht-pill-neutral'
              "
            >
              {{
                f.error
                  ? "失败"
                  : f.checked
                    ? `点播 ${(f.items ?? []).filter((x) => x.kind === "cms").length} · 直播 ${(f.items ?? []).filter((x) => x.kind === "live").length}`
                    : "待刷新"
              }}
            </span>
            <span v-if="f.children" class="ht-pill ht-pill-indigo">
              子仓 {{ f.resolved }} / {{ f.children }}
            </span>
          </div>
          <small v-if="f.error" class="feed-err">{{ f.error }}</small>
        </summary>

        <div class="feed-detail">
          <div class="feed-detail-top">
            <span class="ht-mono">{{ f.url }}</span>
            <el-button
              link
              type="danger"
              :disabled="busy || status.refreshing"
              @click="run(() => remove(f))"
              >移除订阅</el-button
            >
          </div>
          <small v-if="f.checked" class="feed-time">
            上次检查 {{ new Date(f.checked * 1000).toLocaleString() }}
            {{ f.error && f.items ? " · 以下为上次结果" : "" }}
          </small>
          <div v-if="f.items?.length" class="entry-list">
            <div v-for="x in f.items" :key="x.kind + x.url" class="entry">
              <div class="entry-head">
                <span
                  class="ht-pill"
                  :class="x.kind === 'cms' ? 'ht-pill-primary' : 'ht-pill-neutral'"
                >
                  {{ x.kind === "cms" ? "点播" : "直播" }}
                </span>
                <strong>{{ x.name }}</strong>
                <span
                  class="ht-pill"
                  :class="
                    x.ms === null
                      ? 'ht-pill-neutral'
                      : x.ms < 0
                        ? 'ht-pill-danger'
                        : 'ht-pill-ok'
                  "
                >
                  {{
                    x.ms === null
                      ? "未测"
                      : x.ms < 0
                        ? "检测失败"
                        : x.ms + " ms"
                  }}
                </span>
                <span v-if="!x.approved" class="ht-pill ht-pill-warn"
                  >未批准发布</span
                >
              </div>
              <div class="ht-mono entry-url">{{ x.url }}</div>
            </div>
          </div>
        </div>
      </details>
    </div>
  </div>
</template>

<style scoped>
.feeds-card {
  overflow-wrap: anywhere;
}

.tools {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.tools .el-button {
  margin: 0;
}

.add-box {
  padding: 14px;
  border-radius: var(--ht-radius-md);
  background: var(--ht-surface-subtle);
  border: 1px solid var(--ht-border);
  margin-bottom: 14px;
}

.add-grid {
  display: grid;
  grid-template-columns: minmax(140px, 1fr) minmax(220px, 2fr) auto;
  gap: 10px;
  align-items: center;
}

.feed-accordion {
  display: grid;
  gap: 8px;
}

.feed-item {
  border: 1px solid var(--ht-border);
  border-radius: var(--ht-radius-md);
  background: var(--ht-surface-subtle);
  overflow: hidden;
}

.feed-summary {
  list-style: none;
  cursor: pointer;
  padding: 12px 14px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.feed-summary::-webkit-details-marker {
  display: none;
}

.feed-left {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.feed-err {
  color: var(--ht-danger);
  font-size: 12.5px;
}

.feed-detail {
  padding: 12px 14px 14px;
  border-top: 1px solid var(--ht-border);
  background: var(--ht-surface);
  display: grid;
  gap: 10px;
}

.feed-detail-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  color: var(--ht-text-secondary);
}

.feed-time {
  font-size: 12px;
  color: var(--ht-text-muted);
}

.entry-list {
  display: grid;
  gap: 8px;
  max-height: 280px;
  overflow-y: auto;
}

.entry {
  padding: 10px 12px;
  border: 1px solid var(--ht-border);
  border-radius: var(--ht-radius-sm);
  background: var(--ht-surface-subtle);
  display: grid;
  gap: 4px;
}

.entry-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 13px;
}

.entry-url {
  color: var(--ht-text-muted);
}

@media (max-width: 720px) {
  .add-grid {
    grid-template-columns: 1fr;
  }
}
</style>
