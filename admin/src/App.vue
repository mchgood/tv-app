<script setup lang="ts">
import GuideEditor from "./GuideEditor.vue";
import MovieCatalogs from "./MovieCatalogs.vue";
import UpdatePublisher from "./UpdatePublisher.vue";
import Subscriptions from "./Subscriptions.vue";
import HealthPanel from "./HealthPanel.vue";
import type { DeviceGroup, Programme } from "./api";
import OverviewPanel, { type OverviewTarget } from "./OverviewPanel.vue";
import DevicePanel from "./DevicePanel.vue";
import DiagnosticsPanel from "./DiagnosticsPanel.vue";
import GroupsPanel from "./GroupsPanel.vue";
import { nextTick, ref } from "vue";
import {
  ElButton,
  ElInput,
  ElInputNumber,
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
const groupsPanel = ref<InstanceType<typeof GroupsPanel>>();
const devicePanel = ref<InstanceType<typeof DevicePanel>>();
const deviceGroups = ref<DeviceGroup[]>([]);
const guideChannel = ref("");
const overviewKey = ref(0);
type Section = OverviewTarget | "overview" | "groups" | "diagnostics";
const activeSection = ref<Section>("overview");
const navItems: { id: Section; label: string }[] = [
  { id: "overview", label: "家庭概览" },
  { id: "channels", label: "直播频道" },
  { id: "subscriptions", label: "订阅刷新" },
  { id: "health", label: "播放源检测" },
  { id: "catalogs", label: "影视源管理" },
  { id: "updates", label: "应用更新" },
  { id: "groups", label: "家庭分组" },
  { id: "devices", label: "设备管理" },
  { id: "diagnostics", label: "诊断中心" },
];
function bumpOverview() {
  overviewKey.value += 1;
}
async function jumpTo(target: Section) {
  activeSection.value = target;
  await nextTick();
  if (target === "diagnostics") {
    window.scrollTo(0, 0);
    return;
  }
  const el = document.getElementById("section-" + target);
  if (!el) return;
  if (el instanceof HTMLDetailsElement && !el.open) {
    el.open = true;
  }
  el.scrollIntoView({ behavior: "smooth", block: "start" });
}
function applyDraft(next: Draft) {
  state.value = next;
  bumpOverview();
}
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
    bumpOverview();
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
const backups = ref("");
const history = ref<{ revision: number; count: number }[]>([]);
const showVersions = ref(false);
const policy = ref({ firstFrameMs: 5000, stallMs: 8000, retryMs: 30000 });
function versions() {
  run(async () => {
    history.value = await request("releases");
    showVersions.value = true;
  });
}
function restore(id: number) {
  run(async () => {
    await ElMessageBox.confirm(
      "将覆盖当前频道及片库草稿并重新发布为新版本。",
      "恢复版本 v" + id,
      { confirmButtonText: "恢复并发布", cancelButtonText: "取消" },
    );
    const { version, revision } = state.value!;
    state.value = await request("releases/" + id + "/rollback", "POST", {
      version,
      revision,
    });
    syncPolicy();
    bumpOverview();
    showVersions.value = false;
    ElMessage.success("已恢复并发布");
  });
}
function syncPolicy() {
  policy.value = {
    ...(state.value?.playback ?? {
      firstFrameMs: 5000,
      stallMs: 8000,
      retryMs: 30000,
    }),
  };
}
function move(i: number) {
  const rows = [...state.value!.channels];
  rows.splice(i - 1, 0, ...rows.splice(i, 1));
  run(() => save(rows, state.value!.defaultChannelId));
}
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
      activeSection.value = "overview";
      form.value = blank();
    }
    busy.value = false;
  }
}
async function refresh() {
  state.value = await request<Draft>("channels");
  syncPolicy();
  bumpOverview();
}
function signIn() {
  run(async () => {
    await login(password.value);
    password.value = "";
    await refresh();
  });
}
function edit(c = blank()) {
  form.value = { group: "直播", familyOnly: false, ...c, public: false };
  backups.value = (c.backups ?? []).join("\n");
  editing.value = true;
}
async function save(
  channels: Channel[],
  defaultChannelId: string | null,
  playback = state.value!.playback,
) {
  state.value = await request<Draft>("channels", "PUT", {
    channels,
    playback,
    defaultChannelId,
    guide: state.value!.guide?.filter((row) =>
      channels.some((c) => c.id === row.channelId),
    ),
    version: state.value!.version,
  });
  editing.value = false;
  bumpOverview();
  ElMessage.success("草稿已保存，发布后电视生效");
}
function submit() {
  run(async () => {
    const channels = [...state.value!.channels];
    const index = channels.findIndex((c) => c.id === form.value.id);
    const nextBackups = backups.value
      .split("\n")
      .map((x) => x.trim())
      .filter(Boolean);
    const allUrls = new Set([form.value.url, ...nextBackups]);
    const familyOnlyUrls = (form.value.familyOnlyUrls ?? []).filter((u) =>
      allUrls.has(u),
    );
    channels[index < 0 ? channels.length : index] = {
      ...form.value,
      logo: form.value.logo || undefined,
      backups: nextBackups,
      familyOnly: form.value.familyOnly ? true : undefined,
      familyOnlyUrls: familyOnlyUrls.length ? familyOnlyUrls : undefined,
    };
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
    bumpOverview();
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
      <strong><Monitor width="28" />家视</strong>
      <nav class="side-nav" aria-label="后台导航">
        <button
          v-for="item in navItems"
          :key="item.id"
          type="button"
          class="side-link"
          :class="{ active: activeSection === item.id }"
          @click="jumpTo(item.id)"
        >
          {{ item.label }}
        </button>
      </nav>
      <el-button link @click="run(logout)">退出</el-button>
    </aside>
    <main>
      <DiagnosticsPanel
        v-if="activeSection === 'diagnostics'"
        @expired="state = undefined"
      />
      <div v-show="activeSection !== 'diagnostics'">
      <OverviewPanel
        :refresh-key="overviewKey"
        @expired="state = undefined"
        @navigate="jumpTo"
      />
      <header id="section-channels">
        <div>
          <h2>直播频道</h2>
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
      <Subscriptions
        :busy="busy"
        :version="state.version"
        :run="run"
        @saved="applyDraft"
      />
      <details>
        <summary>播放策略与发布历史</summary>
        <div class="policy">
          <label
            >首帧超时（毫秒）<el-input-number
              v-model="policy.firstFrameMs"
              :min="1000"
              :max="60000"
          /></label>
          <label
            >卡顿超时（毫秒）<el-input-number
              v-model="policy.stallMs"
              :min="1000"
              :max="60000"
          /></label>
          <label
            >重试间隔（毫秒）<el-input-number
              v-model="policy.retryMs"
              :min="3000"
              :max="300000"
          /></label>
          <el-button
            :disabled="busy"
            @click="
              run(() => save(state!.channels, state!.defaultChannelId, policy))
            "
            >保存策略</el-button
          >
          <el-button :disabled="busy" @click="versions">发布历史</el-button>
        </div>
      </details>
      <el-dialog
        v-model="showVersions"
        title="发布历史"
        width="min(500px,94vw)"
      >
        <p v-if="!history.length">暂无发布记录</p>
        <p v-for="h in history" :key="h.revision">
          v{{ h.revision }} · {{ h.count }} 个频道
          <el-button
            v-if="h.revision !== state.revision"
            :disabled="busy"
            @click="restore(h.revision)"
            >恢复此版本</el-button
          >
          <span v-else>当前版本</span>
        </p>
      </el-dialog>
      <section>
        <p v-if="!state.channels.length">添加首个频道后，它将成为默认频道。</p>
        <article v-for="(c, i) in state.channels" :key="c.id">
          <div>
            <b>{{ c.number ?? "自动" }}</b><strong>{{ c.name }}</strong
            ><small
              >{{ c.group || "直播" }} ·
              {{ 1 + (c.backups?.length || 0) }} 线</small
            ><mark v-if="c.id === state.defaultChannelId">默认频道</mark>
          </div>
          <div>
            <el-button v-if="i" :disabled="busy" link @click="move(i)"
              >上移</el-button
            >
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
      <HealthPanel
        :draft-version="state.version"
        @expired="state = undefined"
        @changed="bumpOverview"
      />
      <MovieCatalogs
        :draft="state"
        :busy="busy"
        :run="run"
        :blank="blank"
        @saved="applyDraft"
      />
      <UpdatePublisher
        :busy="busy"
        @publish="run"
        @changed="bumpOverview"
      />
      <GroupsPanel
        id="section-groups"
        ref="groupsPanel"
        :global-channels="state.channels"
        @expired="state = undefined"
        @changed="(items) => (deviceGroups = items)"
        @deleted="devicePanel?.reload()"
      />
      <DevicePanel
        ref="devicePanel"
        :groups="deviceGroups"
        @expired="state = undefined"
        @changed="bumpOverview"
        @moved="groupsPanel?.reload()"
      />
      </div>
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
        <el-input v-model.trim="form.group" placeholder="分类" />
        <label
          >频道号（留空自动）<el-input-number
            v-model="form.number"
            :min="1"
            :max="9999"
            :precision="0"
        /></label>
        <el-input
          v-model.trim="form.logo"
          placeholder="公开台标地址（可选）"
          @input="form.public = false"
        />
        <el-input
          v-model="backups"
          type="textarea"
          placeholder="备用线路，每行一条，按优先级从上到下"
          @input="form.public = false"
        />
        <small
          >仅限获准的公开来源。请勿填写凭据、内网地址或带查询参数的链接。</small
        >
        <el-checkbox v-model="form.familyOnly"
          >家庭专属频道（服务端不可达时不自动降级，以电视端为准）</el-checkbox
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
.side-nav {
  display: grid;
  gap: 6px;
}
.side-link {
  border: 0;
  background: transparent;
  color: #cbd7ea;
  text-align: left;
  font: inherit;
  padding: 10px 12px;
  border-radius: 8px;
  cursor: pointer;
}
.side-link:hover {
  background: #1c3356;
  color: white;
}
.side-link.active {
  background: #234674;
  color: white;
  font-weight: 600;
}
aside .el-button {
  margin-top: auto;
  color: white;
}
main {
  margin-left: 212px;
  padding: 4vw;
  min-width: 0;
}
main > div > section + section {
  margin-top: 24px;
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
h2 {
  margin: 0 0 6px;
  font-size: 20px;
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
    flex-wrap: wrap;
    align-items: center;
    width: 100%;
    padding: 12px 14px;
    gap: 10px;
  }
  .side-nav {
    order: 3;
    width: 100%;
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
  }
  .side-link {
    padding: 6px 10px;
    font-size: 13px;
    background: #1a3052;
  }
  aside .el-button {
    margin: 0 0 0 auto;
  }
  main {
    margin: 0;
    padding: 16px 12px;
  }
  section {
    padding: 14px;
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

<style scoped>
details {
  margin: 16px 0;
}
summary {
  cursor: pointer;
  color: #2762a9;
}
.policy {
  display: flex;
  flex-wrap: wrap;
  align-items: end;
  gap: 12px;
  padding: 16px 0;
}
.policy label {
  display: grid;
  gap: 6px;
}
article > div {
  flex-wrap: wrap;
}
</style>
