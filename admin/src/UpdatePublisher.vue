<script setup lang="ts">
import { ref } from "vue";
import { ElButton } from "element-plus";
import { request } from "./api";

defineProps<{ busy: boolean }>();
const emit = defineEmits<{
  publish: [action: () => Promise<void>];
  changed: [];
}>();
const mode = ref("recommended");
const status = ref("");
function submit(event: Event) {
  const form = event.currentTarget as HTMLFormElement;
  const data = new FormData(form);
  status.value = "";
  emit("publish", async () => {
    const result = await request<{ versionName: string; versionCode: number }>(
      "updates",
      "POST",
      data,
    );
    status.value =
      "已发布 " + result.versionName + "（" + result.versionCode + "）";
    form.reset();
    mode.value = "recommended";
    emit("changed");
  });
}
</script>
<template>
  <details id="section-updates">
    <summary>应用更新</summary>
    <p>
      安装包和说明将公开发布。请确认包名、签名和版本与家视一致，勿填写凭据。
    </p>
    <form @submit.prevent="submit">
      <label
        >版本号<input
          required
          type="number"
          name="versionCode"
          min="1"
          max="2100000000"
          placeholder="APK 的 versionCode"
      /></label>
      <label
        >版本名称<input required name="versionName" maxlength="64"
      /></label>
      <label
        >更新说明<textarea required name="notes" maxlength="1000" rows="3" />
      </label>
      <label
        >安装包<input required name="apk" type="file" accept=".apk"
      /></label>
      <label
        >更新策略<select name="mode" v-model="mode">
          <option value="recommended">推荐，可稍后处理</option>
          <option value="silent">静默，仅设置可见</option>
          <option value="required">强制更新</option>
        </select></label
      >
      <label v-if="mode === 'required'"
        ><input
          type="checkbox"
          name="critical"
          value="true"
          required
        />确认涉及重大兼容或安全问题</label
      >
      <el-button type="primary" native-type="submit" :loading="busy"
        >发布应用</el-button
      >
      <output aria-live="polite">{{ status }}</output>
    </form>
  </details>
</template>
<style scoped>
details {
  background: white;
  padding: 20px;
  border-radius: 14px;
  margin-top: 24px;
}
summary {
  cursor: pointer;
  font-size: 18px;
  font-weight: 600;
}
p {
  color: #52647c;
  line-height: 1.6;
}
form {
  max-width: 540px;
  grid-template-columns: minmax(0, 1fr);
}
input:not([type="checkbox"]),
textarea,
select {
  display: block;
  width: 100%;
  margin-top: 6px;
  padding: 10px;
  border: 1px solid #ccd5e1;
  border-radius: 6px;
  font: inherit;
}
output {
  color: #087350;
}
</style>
