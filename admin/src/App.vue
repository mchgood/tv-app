<script setup lang="ts">
import GuideEditor from "./GuideEditor.vue";
import type { Programme } from "./api";
import { ref } from "vue";
import {
  ElButton,
  ElInput,
  ElDialog,
  ElCheckbox,
  ElMessage,
  ElMessageBox,
} from "element-plus";
import { Monitor, Plus, Upload } from "@element-plus/icons-vue";
import {
  request,
  login,
  logout,
  authenticated,
  type Draft,
  type Channel,
} from "./api";
const guideEditor = ref<InstanceType<typeof GuideEditor>>();
const guideChannel = ref("");
function saveGuide(rows: Programme[]) {
  run(async () => {
    const { revision, ...draft } = state.value!;
    const guide = [
      ...(draft.guide ?? []).filter(
        (row) => row.channelId !== guideChannel.value,
      ),
      ...rows,
    ];
    state.value = await request<Draft>("channels", "PUT", { ...draft, guide });
    guideEditor.value?.close();
    ElMessage.success("节目单已保存，发布后电视生效");
  });
}
const password = ref(""),
  busy = ref(false),
  state = ref<Draft>(),
  editing = ref(false);
const blank = (): Channel => ({
  name: "",
  url: "",
  id: Array.from(crypto.getRandomValues(new Uint8Array(16)), (n) =>
    n.toString(16).padStart(2, "0"),
  ).join(""),
  public: false,
});
const form = ref(blank());
async function run(action: () => Promise<void>) {
  if (busy.value) return;
  busy.value = true;
  try {
    await action();
  } catch (e) {
    if (e instanceof Error)
      ElMessage.error(e instanceof TypeError ? "无法连接管理服务" : e.message);
  } finally {
    if (!authenticated()) {
      state.value = undefined;
      editing.value = false;
      form.value = blank();
    }
    busy.value = false;
  }
}
async function refresh() {
  state.value = await request<Draft>("channels");
}
function signIn() {
  run(async () => {
    await login(password.value);
    password.value = "";
    await refresh();
  });
}
function edit(c = blank()) {
  form.value = { ...c, public: false };
  editing.value = true;
}
async function save(channels: Channel[], defaultChannelId: string | null) {
  state.value = await request<Draft>("channels", "PUT", {
    channels,
    defaultChannelId,
    guide: state.value!.guide?.filter((row) =>
      channels.some((c) => c.id === row.channelId),
    ),
    version: state.value!.version,
  });
  editing.value = false;
  ElMessage.success("草稿已保存，发布后电视生效");
}
function submit() {
  run(async () => {
    const channels = [...state.value!.channels];
    const index = channels.findIndex((c) => c.id === form.value.id);
    channels[index < 0 ? channels.length : index] = form.value;
    await save(channels, state.value!.defaultChannelId ?? form.value.id);
  });
}
function remove(c: Channel) {
  run(async () => {
    const next = state.value!.channels.filter((row) => row.id !== c.id);
    const current = state.value!.defaultChannelId === c.id;
    await ElMessageBox.confirm(
      "删除「" +
        c.name +
        "」？" +
        (current && next.length
          ? "将改用「" + next[0].name + "」作为默认频道。"
          : ""),
      "删除频道",
      { confirmButtonText: "确认删除", cancelButtonText: "取消" },
    );
    await save(
      next,
      current ? (next[0]?.id ?? null) : state.value!.defaultChannelId,
    );
  });
}
function publish() {
  run(async () => {
    const { version, revision } = state.value!;
    state.value = await request<Draft>("releases", "POST", {
      version,
      revision,
    });
    ElMessage.success("已发布公开配置");
  });
}
</script>
<template>
  <form v-if="!state" class="login" @submit.prevent="signIn">
    <h1>家视 · 维护后台</h1>
    <el-input
      v-model="password"
      placeholder="维护密码"
      type="password"
      autocomplete="current-password"
      size="large"
    />
    <el-button
      type="primary"
      native-type="submit"
      :loading="busy"
      :disabled="!password"
      size="large"
      >登录</el-button
    >
  </form>
  <template v-else>
    <aside>
      <strong><Monitor width="28" />家视</strong><span>直播管理</span
      ><el-button link @click="run(logout)">退出</el-button>
    </aside>
    <main>
      <header>
        <div>
          <h1>直播频道</h1>
          <small
            >草稿 v{{ state.version }} ·
            <span>{{
              state.revision ? "已发布 v" + state.revision : "尚未发布"
            }}</span></small
          >
        </div>
        <div>
          <el-button :disabled="busy" @click="run(refresh)">刷新</el-button>
          <el-button :icon="Plus" :disabled="busy" @click="edit()"
            >添加频道</el-button
          >
          <el-button
            type="primary"
            :icon="Upload"
            :disabled="busy || !state.channels.length"
            @click="publish"
            >发布配置</el-button
          >
        </div>
      </header>
      <section>
        <p v-if="!state.channels.length">添加首个频道后，它将成为默认频道。</p>
        <article v-for="(c, i) in state.channels" :key="c.id">
          <div>
            <b>{{ i + 1 }}</b><strong>{{ c.name }}</strong
            ><mark v-if="c.id === state.defaultChannelId">默认频道</mark>
          </div>
          <div>
            <el-button
              v-if="c.id !== state.defaultChannelId"
              :disabled="busy"
              link
              type="primary"
              @click="run(() => save(state!.channels, c.id))"
              >设为默认</el-button
            >
            <el-button
              :disabled="busy"
              link
              type="primary"
              @click="
                guideChannel = c.id;
                guideEditor?.open(c, state.guide);
              "
              >节目单</el-button
            >
            <el-button :disabled="busy" link type="primary" @click="edit(c)"
              >编辑</el-button
            ><el-button :disabled="busy" link type="danger" @click="remove(c)"
              >删除</el-button
            >
          </div>
        </article>
      </section>
      <p>
        发布后，电视刷新配置即可取得新频道。已有上次观看记录时优先恢复原频道。
      </p>
    </main>
    <GuideEditor ref="guideEditor" :busy="busy" @save="saveGuide" />
    <el-dialog
      v-model="editing"
      :title="
        state.channels.some((c) => c.id === form.id) ? '编辑频道' : '添加频道'
      "
      width="min(440px,94vw)"
    >
      <form @submit.prevent="submit">
        <el-input
          v-model.trim="form.name"
          maxlength="64"
          placeholder="频道名称"
        />
        <el-input
          v-model.trim="form.url"
          placeholder="公开播放地址"
          @input="form.public = false"
        />
        <small
          >仅限获准的公开来源。请勿填写凭据、内网地址或带查询参数的链接。</small
        >
        <el-checkbox v-model="form.public"
          >确认频道信息和线路可向所有人公开</el-checkbox
        >
        <el-button
          native-type="submit"
          :loading="busy"
          type="primary"
          :disabled="!form.public || !form.name || !form.url"
          >保存草稿</el-button
        >
      </form>
    </el-dialog>
  </template>
</template>
<style>
* {
  box-sizing: border-box;
}
body {
  margin: 0;
  background: #f4f6fa;
  color: #182337;
  font:
    15px "PingFang SC",
    sans-serif;
}
form {
  display: grid;
  gap: 18px;
}
.login,
section {
  background: white;
  border-radius: 14px;
  padding: 22px;
  box-shadow: 0 4px 20px #152e5209;
}
.login {
  margin: 20vh auto;
  width: min(380px, 94vw);
  padding: 32px;
}
aside {
  background: #111f36;
  color: white;
  position: fixed;
  inset: 0 auto 0 0;
  width: 212px;
  display: flex;
  flex-direction: column;
  gap: 26px;
  padding: 28px 18px;
}
aside strong,
article > div {
  display: flex;
  align-items: center;
  gap: 10px;
}
aside strong {
  font-size: 23px;
}
aside span {
  background: #234674;
  padding: 12px;
  border-radius: 8px;
}
aside .el-button {
  margin-top: auto;
  color: white;
}
main {
  margin-left: 212px;
  padding: 4vw;
}
header,
article {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}
header {
  margin-bottom: 24px;
}
h1 {
  margin: 0 0 6px;
  font-size: 24px;
}
article {
  padding: 16px 0;
}
article + article {
  border-top: 1px solid #edf0f6;
}
article strong {
  overflow-wrap: anywhere;
}
small,
p,
b {
  color: #627089;
}
mark {
  white-space: nowrap;
  background: #e7f6ee;
  color: #127251;
  padding: 5px;
  border-radius: 5px;
  font-size: 12px;
}
@media (max-width: 760px) {
  aside {
    position: static;
    flex-direction: row;
    align-items: center;
    width: 100%;
    padding: 12px 16px;
    gap: 12px;
  }
  aside span {
    padding: 6px;
  }
  aside .el-button {
    margin: 0 0 0 auto;
  }
  main {
    margin: 0;
    padding: 20px 12px;
  }
  section {
    padding: 0 14px;
    display: flow-root;
  }
  article {
    display: grid;
    gap: 4px;
  }
  article .el-button {
    min-height: 42px;
  }
  header .el-button + .el-button {
    margin-left: 5px;
  }
  .el-checkbox__label {
    white-space: normal;
  }
}
</style>
