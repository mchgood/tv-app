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
    width="min(560px,94vw)"
  >
    <form class="ht-dialog-form" @submit.prevent="submit" @input="approved = false">
      <p class="ht-banner ht-banner-info">
        按本机时间填写。仅限获准的公开地址，无回看服务请留空。
      </p>

      <div class="guide-rows">
        <fieldset v-for="(row, i) in rows" :key="i" class="guide-fieldset">
          <div class="guide-head">
            <strong>节目 #{{ i + 1 }}</strong>
            <el-button
              link
              type="danger"
              @click="
                rows.splice(i, 1);
                approved = false;
              "
              >移除节目</el-button
            >
          </div>
          <el-input
            v-model.trim="row.title"
            maxlength="96"
            placeholder="节目名称"
            required
          />
          <div class="time-grid">
            <label class="ht-field">
              <span class="ht-field-hint">开始时间</span>
              <input
                type="datetime-local"
                step="1"
                v-model="row.start"
                required
                class="ht-input"
              />
            </label>
            <label class="ht-field">
              <span class="ht-field-hint">结束时间</span>
              <input
                type="datetime-local"
                step="1"
                v-model="row.end"
                required
                class="ht-input"
              />
            </label>
          </div>
          <el-input
            v-model.trim="row.replayUrl"
            placeholder="公开回看地址（可选）"
          />
        </fieldset>
      </div>

      <div>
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
      </div>

      <el-checkbox v-model="approved" @input.stop
        >确认节目单和回看地址可公开</el-checkbox
      >

      <div class="ht-dialog-footer">
        <el-button @click="visible = false">取消</el-button>
        <el-button
          type="primary"
          native-type="submit"
          :disabled="!approved || busy"
          >保存节目单</el-button
        >
      </div>
    </form>
  </el-dialog>
</template>

<style scoped>
.guide-rows {
  display: grid;
  gap: 10px;
  max-height: 46vh;
  overflow-y: auto;
}

.guide-fieldset {
  border: 1px solid var(--ht-border);
  border-radius: var(--ht-radius-md);
  background: var(--ht-surface-subtle);
  padding: 12px 14px;
  margin: 0;
  min-width: 0;
  display: grid;
  gap: 10px;
}

.guide-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.time-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

@media (max-width: 560px) {
  .time-grid {
    grid-template-columns: 1fr;
  }
}
</style>
