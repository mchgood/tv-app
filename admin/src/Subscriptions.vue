<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { ElButton, ElCheckbox, ElInput, ElMessage } from "element-plus";
import { Refresh, Upload } from "@element-plus/icons-vue";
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

const activeFeeds = computed(() => feeds.value.filter((f) => f.active));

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
  ElMessage.success("订阅已刷新");
}

onMounted(() => props.run(load));
</script>

<template>
  <section id="section-subscriptions" class="ht-page">
    <header class="ht-page-header">
      <div>
        <h1 class="ht-page-title">订阅导入与刷新</h1>
        <p class="ht-page-desc">
          批量导入 M3U、TXT 或 JSON 直播源并自动合并去重。外部订阅确认后每小时刷新草稿，发布后电视生效。
        </p>
      </div>
      <div class="ht-page-actions">
        <el-button :icon="Refresh" :disabled="busy" @click="run(load)"
          >刷新状态</el-button
        >
        <el-button
          v-if="activeFeeds.length"
          type="primary"
          :icon="Refresh"
          :disabled="busy"
          @click="run(refresh)"
          >立即刷新订阅</el-button
        >
      </div>
    </header>

    <p class="ht-banner ht-banner-info">
      仅导入获准公开的频道和台标，请勿包含凭据或内网敏感地址。导入后将写入频道草稿，不会自动覆盖线上正在播放的配置。
    </p>

    <!-- 导入与预览主卡片 -->
    <div class="ht-card import-card">
      <div class="ht-card-head">
        <div>
          <h2 class="ht-card-title">导入直播源</h2>
          <p class="ht-card-subtitle">
            支持粘贴 M3U / TXT / JSON 文本，或选择服务端已配置的外部订阅。
          </p>
        </div>
      </div>

      <div class="import-form">
        <label v-if="feeds.length" class="ht-field">
          <span class="ht-field-label">导入方式</span>
          <select
            v-model="source"
            class="ht-select"
            aria-label="导入方式"
            :disabled="busy"
          >
            <option value="">粘贴内容（单次导入）</option>
            <option v-for="f in feeds" :key="f.source" :value="f.source">
              {{ f.source }}
            </option>
          </select>
        </label>

        <label v-if="!source" class="ht-field">
          <span class="ht-field-label">订阅文本内容</span>
          <el-input
            v-model="text"
            :disabled="busy"
            type="textarea"
            :rows="6"
            placeholder="粘贴 M3U、TXT 或 JSON"
          />
        </label>

        <div class="form-actions">
          <el-button
            type="primary"
            plain
            :disabled="busy || (!source && !text.trim())"
            @click="run(inspect)"
            >预览订阅</el-button
          >
        </div>
      </div>

      <div v-if="preview" class="preview-box">
        <div class="preview-head">
          <div>
            <strong>解析到 {{ preview.channels.length }} 个频道</strong>
            <span class="ht-pill ht-pill-warn"
              >合并 {{ preview.duplicates }} 条重复项</span
            >
          </div>
        </div>

        <ul class="preview-list">
          <li v-for="c in preview.channels" :key="c.id" class="preview-item">
            <div class="preview-title">
              <strong>{{ c.name }}</strong>
              <span class="ht-pill ht-pill-neutral">{{ c.group }}</span>
              <span class="meta-text"
                >{{ 1 + (c.backups?.length || 0) }} 线 ·
                {{ c.logo || "无台标" }}</span
              >
            </div>
            <div class="preview-urls">
              <small
                v-for="url in [c.url, ...(c.backups || [])]"
                :key="url"
                class="ht-mono"
                >{{ url }}</small
              >
            </div>
          </li>
        </ul>

        <div class="preview-confirm">
          <el-checkbox v-model="confirmed" :disabled="busy"
            >确认订阅内容可公开</el-checkbox
          >
          <el-button
            type="primary"
            :icon="Upload"
            :disabled="busy || !confirmed"
            @click="run(apply)"
            >导入草稿</el-button
          >
        </div>
      </div>
    </div>

    <!-- 已启用的定时订阅 -->
    <div class="ht-card">
      <div class="ht-card-head">
        <div>
          <h2 class="ht-card-title">已启用外部订阅</h2>
          <p class="ht-card-subtitle">
            共 {{ activeFeeds.length }} 个正在按小时自动刷新
          </p>
        </div>
      </div>

      <div v-if="!activeFeeds.length" class="ht-empty">
        暂无已启用的外部定时订阅，可在上方粘贴列表完成单次导入，或选择服务端配置的订阅源后导入。
      </div>

      <div v-else class="feed-list">
        <div v-for="f in activeFeeds" :key="f.source" class="feed-row">
          <div class="feed-info">
            <strong class="ht-mono">{{ f.source }}</strong>
            <small>已刷新 {{ f.runs }} 次</small>
          </div>
          <span
            class="ht-pill"
            :class="f.error ? 'ht-pill-danger' : 'ht-pill-ok'"
          >
            {{ f.error || "正常" }}
          </span>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.import-form {
  display: grid;
  gap: 14px;
}

.form-actions {
  display: flex;
  gap: 10px;
}

.preview-box {
  margin-top: 20px;
  padding-top: 18px;
  border-top: 1px solid var(--ht-border);
  display: grid;
  gap: 14px;
}

.preview-head > div {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.preview-list {
  list-style: none;
  margin: 0;
  padding: 0;
  max-height: 320px;
  overflow-y: auto;
  border: 1px solid var(--ht-border);
  border-radius: var(--ht-radius-md);
  background: var(--ht-surface-subtle);
}

.preview-item {
  padding: 12px 14px;
  border-top: 1px solid var(--ht-border);
  display: grid;
  gap: 6px;
}

.preview-item:first-child {
  border-top: 0;
}

.preview-title {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.meta-text {
  font-size: 12.5px;
  color: var(--ht-text-muted);
}

.preview-urls {
  display: grid;
  gap: 2px;
  color: var(--ht-text-secondary);
}

.preview-confirm {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.feed-list {
  display: grid;
  gap: 10px;
}

.feed-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 12px 14px;
  border: 1px solid var(--ht-border);
  border-radius: var(--ht-radius-md);
  background: var(--ht-surface-subtle);
}

.feed-info {
  display: grid;
  gap: 4px;
  min-width: 0;
}

.feed-info small {
  font-size: 12px;
  color: var(--ht-text-muted);
}
</style>
