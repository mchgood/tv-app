<script setup lang="ts">
import { ref } from "vue";
import { ElButton } from "element-plus";
import { UploadFilled } from "@element-plus/icons-vue";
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
  <section id="section-updates" class="ht-page">
    <header class="ht-page-header">
      <div>
        <h1 class="ht-page-title">应用更新</h1>
        <p class="ht-page-desc">
          上传电视端 APK 安装包与更新说明，按推荐、静默或强制策略向家庭电视发布新版本。
        </p>
      </div>
    </header>

    <p class="ht-banner ht-banner-warn">
      安装包和更新说明将公开发布。请确认包名、签名和版本号与家视一致，切勿在说明中填写任何凭据或私有地址。
    </p>

    <div class="ht-card update-card">
      <div class="ht-card-head">
        <div>
          <h2 class="ht-card-title">发布新版本</h2>
          <p class="ht-card-subtitle">
            上传后的安装包将自动计算校验值，电视端需通过 HTTPS 配置入口执行在线更新检查。
          </p>
        </div>
      </div>

      <form class="update-form" @submit.prevent="submit">
        <div class="two-col">
          <label class="ht-field">
            <span class="ht-field-label">版本号</span>
            <input
              required
              type="number"
              name="versionCode"
              min="1"
              max="2100000000"
              placeholder="APK 的 versionCode"
              class="ht-input"
            />
          </label>

          <label class="ht-field">
            <span class="ht-field-label">版本名称</span>
            <input
              required
              name="versionName"
              maxlength="64"
              placeholder="例如 1.0.0"
              class="ht-input"
            />
          </label>
        </div>

        <label class="ht-field">
          <span class="ht-field-label">更新说明</span>
          <textarea
            required
            name="notes"
            maxlength="1000"
            rows="4"
            placeholder="简要说明本次改善内容，方便家人查看"
            class="ht-textarea"
          />
        </label>

        <div class="two-col">
          <label class="ht-field">
            <span class="ht-field-label">安装包</span>
            <input
              required
              name="apk"
              type="file"
              accept=".apk"
              class="ht-input file-input"
            />
          </label>

          <label class="ht-field">
            <span class="ht-field-label">更新策略</span>
            <select name="mode" v-model="mode" class="ht-select">
              <option value="recommended">推荐，可稍后处理</option>
              <option value="silent">静默，仅设置可见</option>
              <option value="required">强制更新</option>
            </select>
          </label>
        </div>

        <label v-if="mode === 'required'" class="critical-check">
          <input type="checkbox" name="critical" value="true" required />
          <span>确认涉及重大兼容或安全问题（强制更新将阻断旧版本继续使用）</span>
        </label>

        <div class="form-footer">
          <el-button
            type="primary"
            native-type="submit"
            :icon="UploadFilled"
            :loading="busy"
            >发布应用</el-button
          >
          <output aria-live="polite" class="publish-output">{{
            status
          }}</output>
        </div>
      </form>
    </div>
  </section>
</template>

<style scoped>
.update-card {
  max-width: 760px;
}

.update-form {
  display: grid;
  gap: 16px;
}

.two-col {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}

.file-input {
  padding: 7px 10px;
}

.critical-check {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 12px;
  border-radius: var(--ht-radius-sm);
  background: var(--ht-danger-soft);
  border: 1px solid var(--ht-danger-border);
  color: #991b1b;
  font-size: 13px;
  cursor: pointer;
}

.form-footer {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
}

.publish-output {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--ht-ok);
}

@media (max-width: 640px) {
  .two-col {
    grid-template-columns: 1fr;
  }
}
</style>
