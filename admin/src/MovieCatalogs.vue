<script setup lang="ts">
import SourceFeeds from "./SourceFeeds.vue";
import { computed, ref, watch } from "vue";
import {
  ElButton,
  ElDialog,
  ElInput,
  ElCheckbox,
  ElMessage,
  ElMessageBox,
} from "element-plus";
import { authenticated, request, type Channel, type Draft } from "./api";

type Source = Channel & { kind: "cms" | "json"; enabled: boolean };
const props = defineProps<{
  draft: Draft;
  busy: boolean;
  blank: () => Channel;
  run: (action: () => Promise<void>) => Promise<void>;
}>();
const emit = defineEmits<{ saved: [Draft] }>();
const rows = ref<Source[]>(),
  editing = ref(false);
const blank = (): Source => ({ ...props.blank(), kind: "cms", enabled: true });
const form = ref(blank());
const message = ref("");
watch(
  () => props.draft,
  async (draft, _, cleanup) => {
    let active = true;
    cleanup(() => (active = false));
    rows.value = undefined;
    message.value = "正在读取片库…";
    try {
      const data = await request<{ catalogs: Source[]; version: number }>(
        "catalogs",
      );
      if (!active) return;
      if (data.version === draft.version) rows.value = data.catalogs;
      else message.value = "草稿已变化，请刷新";
    } catch {
      if (active) message.value = "片库暂不可用，请刷新重试";
    }
  },
  { immediate: true },
);
async function save(catalogs: Source[]) {
  const next = await request<Draft>("catalogs", "PUT", {
    version: props.draft.version,
    catalogs,
  });
  editing.value = false;
  emit("saved", next);
  ElMessage.success("片库已保存，发布后生效");
}
function remove(row: Source) {
  props.run(async () => {
    await ElMessageBox.confirm("删除「" + row.name + "」？", "删除片库", {
      confirmButtonText: "确认删除",
      cancelButtonText: "取消",
    });
    await save(rows.value!.filter((r) => r.id !== row.id));
  });
}
type Entry = { name: string; url: string };
type Preview = { items: Entry[]; skipped: Record<string, number> };
const reasons: Record<string, string> = {
  duplicate: "重复",
  unsupported: "格式不支持",
  blocked: "已过滤",
  unapproved: "未获准公开",
  live: "直播另管",
};
const importing = ref(false),
  confirmed = ref(false),
  content = ref(""),
  feed = ref("");
const feeds = ref<{ source: string }[]>([]),
  preview = ref<Preview>(),
  selected = ref<string[]>([]);
const results = ref<Record<string, string>>({});
const remaining = computed(() => 16 - (rows.value?.length ?? 0));
const exportable = computed(
  () => rows.value?.filter((row) => row.kind === "cms" && row.enabled) ?? [],
);
function resetPreview() {
  preview.value = undefined;
  selected.value = [];
  confirmed.value = false;
}
watch([content, feed, () => props.draft.version], resetPreview);
async function openImport() {
  content.value = "";
  feed.value = "";
  resetPreview();
  feeds.value = await request("subscriptions");
  importing.value = true;
}
async function inspect() {
  resetPreview();
  const data = await request<Preview>("catalogs/preview", "POST", {
    version: props.draft.version,
    ...(feed.value ? { source: feed.value } : { text: content.value }),
  });
  preview.value = data;
  selected.value = data.items.slice(0, remaining.value).map((item) => item.url);
}
async function applyImport() {
  if (
    !preview.value ||
    !confirmed.value ||
    !selected.value.length ||
    selected.value.length > remaining.value
  )
    return;
  const additions = preview.value.items
    .filter((item) => selected.value.includes(item.url))
    .map((item) => ({ ...blank(), ...item, public: true }));
  await save([...rows.value!, ...additions]);
  importing.value = false;
}
function exportList() {
  const data = {
    name: "家视点播源",
    version: 2,
    sources: exportable.value.map(({ name, url }) => ({ name, url })),
  };
  const a = document.createElement("a");
  a.href = URL.createObjectURL(
    new Blob([JSON.stringify(data, null, 2)], { type: "application/json" }),
  );
  a.download = "LibreTV-SourceList.json";
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 1000);
}
async function move(i: number, delta: number) {
  const list = rows.value!.slice();
  const [row] = list.splice(i, 1);
  list.splice(i + delta, 0, row);
  await save(list);
}
async function saveForm() {
  const list = rows.value!;
  const key = (url: string) => url.replace(/\/+$/, "");
  if (
    list.some(
      (row) => row.id !== form.value.id && key(row.url) === key(form.value.url),
    )
  )
    throw new Error("该片库地址已存在");
  delete results.value[form.value.id];
  await save(
    list.some((row) => row.id === form.value.id)
      ? list.map((row) => (row.id === form.value.id ? form.value : row))
      : [...list, form.value],
  );
}
async function check(row: Source) {
  const start = performance.now();
  results.value[row.id] = "检测中…";
  try {
    const data = await request<{ count: number }>(
      "catalogs/check",
      "POST",
      row,
    );
    results.value[row.id] =
      data.count + " 条 · " + Math.round(performance.now() - start) + " ms";
  } catch (e) {
    if (!authenticated()) throw e;
    results.value[row.id] =
      e instanceof TypeError
        ? "无法连接管理服务"
        : e instanceof Error
          ? e.message
          : "检测失败";
  }
}
async function checkAll() {
  const queue = rows.value!.slice();
  async function worker() {
    while (queue.length) await check(queue.shift()!);
  }
  await Promise.all([worker(), worker(), worker()]);
}

async function loadFile(event: Event) {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  input.value = "";
  if (!file) return;
  content.value = "";
  resetPreview();
  if (file.size > 900000) {
    ElMessage.error("文件超过 900000 字节");
    return;
  }
  await props.run(async () => {
    content.value = await file.text();
  });
}
</script>
<template>
  <section id="section-catalogs">
    <header>
      <h2>影视源管理</h2>
      <small v-if="rows"
        >已启用 {{ rows.filter((r) => r.enabled).length }} 个 · 共
        {{ rows.length }} / 16 个</small
      >
    </header>
    <SourceFeeds
      :busy="busy || !rows"
      :run="run"
      @preview="
        (items) =>
          run(async () => {
            await openImport();
            content = JSON.stringify({ sources: items });
            await inspect();
          })
      "
    />
    <div class="actions">
      <el-button
        type="primary"
        :disabled="busy || !rows || !remaining"
        @click="run(openImport)"
        >导入源列表</el-button
      >
      <el-button
        :disabled="busy || !rows || !remaining"
        @click="
          form = blank();
          editing = true;
        "
        >添加片库</el-button
      >
      <el-button :disabled="busy || !rows?.length" @click="run(checkAll)"
        >全部检测</el-button
      >
      <el-button :disabled="busy || !exportable.length" @click="exportList"
        >导出 LibreTV</el-button
      >
    </div>
    <p>
      按下发顺序排列，发布后生效。检测仅反映服务器读取列表的结果，电视直连可能不同。导出仅含已启用的苹果
      CMS。
    </p>
    <el-dialog
      v-model="importing"
      title="导入点播源"
      width="min(620px,94vw)"
      :close-on-click-modal="false"
      @closed="
        content = '';
        resetPreview();
      "
    >
      <select v-model="feed" aria-label="片源列表来源" :disabled="busy">
        <option value="">粘贴内容或选择文件</option>
        <option v-for="f in feeds" :key="f.source" :value="f.source">
          {{ f.source }}
        </option>
      </select>
      <template v-if="!feed">
        <input
          type="file"
          accept=".json,application/json"
          :disabled="busy"
          aria-label="选择 JSON 文件"
          @change="loadFile"
        />
        <el-input
          type="textarea"
          v-model="content"
          :disabled="busy"
          :rows="4"
          maxlength="900000"
          placeholder="粘贴 LibreTV-SourceList 或 TVBox JSON"
        />
      </template>
      <p>
        仅追加已批准的公开 CMS
        接口。直播列表请使用「订阅刷新」，不执行插件。远程列表按本次预览导入，不自动同步。
      </p>
      <el-button
        :disabled="busy || (!feed && !content.trim())"
        @click="run(inspect)"
        >预览片源</el-button
      >
      <template v-if="preview">
        <p>
          可导入 {{ preview.items.length }} 个 · 已选 {{ selected.length }} /
          剩余 {{ remaining }} 个
        </p>
        <small v-for="(n, k) in preview.skipped" :key="k"
          >{{ reasons[k] }} {{ n }}　</small
        >
        <p v-if="preview.skipped.unapproved">
          请先由部署者核准来源并加入 PUBLIC_ORIGINS。
        </p>
        <div class="choices">
          <label v-for="item in preview.items" :key="item.url">
            <input
              type="checkbox"
              :value="item.url"
              v-model="selected"
              :disabled="
                busy ||
                (!selected.includes(item.url) && selected.length >= remaining)
              "
            />
            {{ item.name }} · {{ item.url }}
          </label>
        </div>
        <el-checkbox v-model="confirmed" :disabled="busy"
          >确认所选接口可公开</el-checkbox
        >
        <el-button
          type="primary"
          :disabled="busy || !confirmed || !selected.length"
          @click="run(applyImport)"
          >添加到草稿</el-button
        >
      </template>
    </el-dialog>
    <p v-if="!rows">{{ message }}</p>
    <p v-else-if="!rows.length">
      添加苹果 CMS 或自定义 JSON 接口，随频道一起发布。
    </p>
    <div class="source" v-for="(row, i) in rows" :key="row.id">
      <strong>{{ i + 1 }}. {{ row.name }}</strong
      ><small
        >{{ row.kind === "cms" ? "苹果 CMS" : "自定义 JSON" }} ·
        {{ row.enabled ? "已启用" : "已停用" }}</small
      >
      <small v-if="results[row.id]" role="status">{{ results[row.id] }}</small>
      <div class="actions">
        <el-button
          link
          :disabled="busy || i === 0"
          @click="run(() => move(i, -1))"
          >上移</el-button
        >
        <el-button
          link
          :disabled="busy || i === rows!.length - 1"
          @click="run(() => move(i, 1))"
          >下移</el-button
        >
        <el-button
          link
          :disabled="busy"
          @click="
            form = { ...row, public: false };
            editing = true;
          "
          >编辑</el-button
        >
        <el-button
          link
          type="primary"
          :disabled="busy"
          @click="run(() => check(row))"
          >检测</el-button
        >
        <el-button
          link
          :disabled="busy"
          @click="
            run(() =>
              save(
                rows!.map((r) =>
                  r.id === row.id ? { ...r, enabled: !r.enabled } : r,
                ),
              ),
            )
          "
          >{{ row.enabled ? "停用" : "启用" }}</el-button
        >
        <el-button link type="danger" :disabled="busy" @click="remove(row)"
          >删除片库</el-button
        >
      </div>
    </div>
    <el-dialog
      v-model="editing"
      :title="rows?.some((r) => r.id === form.id) ? '编辑片库' : '添加片库'"
      width="min(440px,94vw)"
    >
      <form @submit.prevent="run(saveForm)">
        <el-input
          placeholder="片库名称"
          maxlength="64"
          v-model.trim="form.name"
        />
        <select aria-label="接口类型" v-model="form.kind">
          <option value="cms">苹果 CMS</option>
          <option value="json">自定义 JSON</option>
        </select>
        <el-input placeholder="公开接口地址" v-model.trim="form.url" />
        <p>仅填写已获准公开的地址，请勿包含密钥或查询参数。</p>
        <el-checkbox v-model="form.public">确认片库接口可公开</el-checkbox>
        <el-button
          native-type="submit"
          type="primary"
          :disabled="busy || !form.public || !form.name || !form.url"
          >保存片库</el-button
        >
      </form></el-dialog
    >
  </section>
</template>
<style scoped>
.actions {
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
}
.actions .el-button {
  margin: 0;
}
.choices {
  max-height: 28vh;
  overflow: auto;
  margin: 12px 0;
}
.choices label {
  display: block;
  overflow-wrap: anywhere;
  padding: 8px 0;
}
input[type="file"] {
  display: block;
  margin: 12px 0;
  max-width: 100%;
}
p,
small {
  line-height: 1.6;
}

.source {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  padding: 14px 0;
  border-top: 1px solid #edf0f6;
  overflow-wrap: anywhere;
}
.source div {
  margin-left: auto;
}
select {
  padding: 9px;
  background: white;
  border: 1px solid #dcdfe6;
  border-radius: 4px;
}
</style>
