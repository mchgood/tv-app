<script setup lang="ts">
import { ref } from "vue";
import {
  ElButton,
  ElCheckbox,
  ElDialog,
  ElInput,
  ElMessage,
} from "element-plus";
import type { Channel, Programme } from "./api";

defineProps<{ busy: boolean }>();
const emit = defineEmits<{ save: [rows: Programme[]] }>();
const visible = ref(false);
const approved = ref(false);
const target = ref<Channel>();
const rows = ref<
  { title: string; start: string; end: string; replayUrl: string }[]
>([]);

function local(seconds: number) {
  const date = new Date(seconds * 1000);
  return new Date(date.getTime() - date.getTimezoneOffset() * 60000)
    .toISOString()
    .slice(0, 19);
}
function open(channel: Channel, guide: Programme[] = []) {
  target.value = channel;
  approved.value = false;
  rows.value = guide
    .filter((r) => r.channelId === channel.id)
    .sort((a, b) => a.start - b.start)
    .map((r) => ({
      title: r.title,
      start: local(r.start),
      end: local(r.end),
      replayUrl: r.replayUrl ?? "",
    }));
  visible.value = true;
}
function submit() {
  const result = rows.value
    .map((r) => ({
      channelId: target.value!.id,
      title: r.title,
      start: Date.parse(r.start) / 1000,
      end: Date.parse(r.end) / 1000,
      replayUrl: r.replayUrl || undefined,
    }))
    .sort((a, b) => a.start - b.start);
  if (
    result.some(
      (r, i) =>
        !r.title ||
        !(r.end > r.start) ||
        (i > 0 && result[i - 1].end > r.start),
    )
  ) {
    ElMessage.error("请填写节目名并检查起止时间，时段不能重叠");
    return;
  }
  emit("save", result);
}
defineExpose({ open, close: () => (visible.value = false) });
</script>
<template>
  <el-dialog
    v-model="visible"
    :title="target?.name + ' · 节目单'"
    width="min(530px,94vw)"
  >
    <form @submit.prevent="submit" @input="approved = false">
      <small>按本机时间填写。仅限获准的公开地址，无回看服务请留空。</small>
      <fieldset v-for="(row, i) in rows" :key="i">
        <el-input
          v-model.trim="row.title"
          maxlength="96"
          placeholder="节目名称"
          required
        />
        <label
          >开始时间<input
            type="datetime-local"
            step="1"
            v-model="row.start"
            required
        /></label>
        <label
          >结束时间<input
            type="datetime-local"
            step="1"
            v-model="row.end"
            required
        /></label>
        <el-input
          v-model.trim="row.replayUrl"
          placeholder="公开回看地址（可选）"
        />
        <el-button
          link
          type="danger"
          @click="
            rows.splice(i, 1);
            approved = false;
          "
          >移除节目</el-button
        >
      </fieldset>
      <el-button
        @click="
          rows.push({
            title: '',
            start: rows.at(-1)?.end ?? '',
            end: '',
            replayUrl: '',
          });
          approved = false;
        "
        >添加节目</el-button
      >
      <el-checkbox v-model="approved" @input.stop
        >确认节目单和回看地址可公开</el-checkbox
      >
      <el-button
        type="primary"
        native-type="submit"
        :disabled="!approved || busy"
        >保存节目单</el-button
      >
    </form>
  </el-dialog>
</template>
<style scoped>
fieldset {
  border: 1px solid #dae2ec;
  border-radius: 8px;
  min-width: 0;
  margin: 12px 0;
  display: grid;
  gap: 10px;
}
label {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
input {
  min-width: 0;
  max-width: 100%;
}
</style>
