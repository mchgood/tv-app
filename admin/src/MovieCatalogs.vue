<script setup lang="ts">
import { ref, watch } from "vue";
import {
  ElButton,
  ElDialog,
  ElInput,
  ElCheckbox,
  ElMessage,
  ElMessageBox,
} from "element-plus";
import { request, type Channel, type Draft } from "./api";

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
function check(row: Source) {
  props.run(async () => {
    const result = await request<{ count: number }>(
      "catalogs/check",
      "POST",
      row,
    );
    ElMessage.success("接口格式正常，返回 " + result.count + " 条记录");
  });
}
</script>
<template>
  <section id="section-catalogs">
    <header>
      <h2>电影片库</h2>
      <el-button
        :disabled="busy || !rows"
        @click="
          form = blank();
          editing = true;
        "
        >添加片库</el-button
      >
    </header>
    <p v-if="!rows">{{ message }}</p>
    <p v-else-if="!rows.length">
      添加苹果 CMS 或自定义 JSON 接口，随频道一起发布。
    </p>
    <div class="source" v-for="row in rows" :key="row.id">
      <strong>{{ row.name }}</strong><small
        >{{ row.kind === "cms" ? "苹果 CMS" : "自定义 JSON" }} ·
        {{ row.enabled ? "已启用" : "已停用" }}</small
      >
      <div>
        <el-button link type="primary" :disabled="busy" @click="check(row)"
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
    <el-dialog v-model="editing" title="添加片库" width="min(440px,94vw)">
      <form @submit.prevent="run(() => save([...rows!, form]))">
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
