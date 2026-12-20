<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from "vue";
import { ElButton, ElInput, ElMessage } from "element-plus";
import {
  Close,
  Connection,
  DataAnalysis,
  Film,
  Grid,
  Lock,
  Menu as MenuIcon,
  Monitor,
  Odometer,
  Refresh,
  SwitchButton,
  Upload,
  UploadFilled,
  UserFilled,
  VideoCamera,
} from "@element-plus/icons-vue";
import ChannelsPanel from "./ChannelsPanel.vue";
import DevicePanel from "./DevicePanel.vue";
import DiagnosticsPanel from "./DiagnosticsPanel.vue";
import GroupsPanel from "./GroupsPanel.vue";
import GuideEditor from "./GuideEditor.vue";
import HealthPanel from "./HealthPanel.vue";
import MovieCatalogs from "./MovieCatalogs.vue";
import OverviewPanel, { type OverviewTarget } from "./OverviewPanel.vue";
import Subscriptions from "./Subscriptions.vue";
import UpdatePublisher from "./UpdatePublisher.vue";
import {
  authenticated,
  login,
  logout,
  request,
  type Channel,
  type DeviceGroup,
  type Draft,
  type Programme,
} from "./api";

type Section = OverviewTarget | "overview" | "groups" | "diagnostics";

interface NavItem {
  id: Section;
  label: string;
  desc: string;
  group: "概览" | "内容与源" | "家庭与运维";
  icon: unknown;
}

const navItems: NavItem[] = [
  {
    id: "overview",
    label: "家庭概览",
    desc: "设备、线路、片库与发版状态总览",
    group: "概览",
    icon: Odometer,
  },
  {
    id: "channels",
    label: "直播频道",
    desc: "频道编排、默认台、线路与节目单",
    group: "内容与源",
    icon: VideoCamera,
  },
  {
    id: "subscriptions",
    label: "订阅刷新",
    desc: "直播源导入、合并去重与定时刷新",
    group: "内容与源",
    icon: Refresh,
  },
  {
    id: "health",
    label: "播放源检测",
    desc: "服务端健康探测与家庭专属保护",
    group: "内容与源",
    icon: Connection,
  },
  {
    id: "catalogs",
    label: "影视源管理",
    desc: "多仓订阅池、LibreTV 导入导出与点播片库",
    group: "内容与源",
    icon: Film,
  },
  {
    id: "groups",
    label: "家庭分组",
    desc: "分设备差异化配置、长辈模式与家长 PIN",
    group: "家庭与运维",
    icon: Grid,
  },
  {
    id: "devices",
    label: "设备管理",
    desc: "电视接入上限、离线宽限期与分组指派",
    group: "家庭与运维",
    icon: UserFilled,
  },
  {
    id: "updates",
    label: "应用更新",
    desc: "电视端 APK 发版与更新策略配置",
    group: "家庭与运维",
    icon: UploadFilled,
  },
  {
    id: "diagnostics",
    label: "诊断中心",
    desc: "电视端明确授权的匿名故障事件排查",
    group: "家庭与运维",
    icon: DataAnalysis,
  },
];

const navGroups = ["概览", "内容与源", "家庭与运维"] as const;
const validSections = new Set<Section>(navItems.map((i) => i.id));

function readSectionFromHash(): Section {
  const raw = window.location.hash.replace(/^#\/?/, "") as Section;
  return validSections.has(raw) ? raw : "overview";
}

const activeSection = ref<Section>(readSectionFromHash());
const mobileNavOpen = ref(false);
const guideEditor = ref<InstanceType<typeof GuideEditor>>();
const guideChannel = ref("");
const deviceGroups = ref<DeviceGroup[]>([]);
const overviewKey = ref(0);

const password = ref("");
const busy = ref(false);
const state = ref<Draft>();

const currentNav = computed(
  () => navItems.find((n) => n.id === activeSection.value) ?? navItems[0],
);

const hasUnpublished = computed(
  () =>
    !!state.value &&
    state.value.channels.length > 0 &&
    state.value.version > state.value.revision,
);

const blank = (): Channel => ({
  name: "",
  url: "",
  id: Array.from(crypto.getRandomValues(new Uint8Array(16)), (n) =>
    n.toString(16).padStart(2, "0"),
  ).join(""),
  public: false,
});

function bumpOverview() {
  overviewKey.value += 1;
}

function jumpTo(target: Section) {
  activeSection.value = target;
  mobileNavOpen.value = false;
  if (window.location.hash !== "#" + target) {
    window.history.replaceState(null, "", "#" + target);
  }
  window.scrollTo({ top: 0, behavior: "instant" as ScrollBehavior });
  if (target === "overview") {
    bumpOverview();
  }
  if (target === "devices") {
    loadGroupsQuietly();
  }
}

function onHashChange() {
  activeSection.value = readSectionFromHash();
}

onMounted(() => window.addEventListener("hashchange", onHashChange));
onUnmounted(() => window.removeEventListener("hashchange", onHashChange));

async function loadGroupsQuietly() {
  try {
    const result = await request<{ groups: DeviceGroup[] }>("groups");
    deviceGroups.value = result.groups;
  } catch {
    // 分组接口失败不阻断其他模块
  }
}

function applyDraft(next: Draft) {
  state.value = next;
  bumpOverview();
}

async function run(action: () => Promise<void>) {
  if (busy.value) return;
  busy.value = true;
  try {
    await action();
  } catch (e) {
    if (e instanceof Error) {
      ElMessage.error(e instanceof TypeError ? "无法连接管理服务" : e.message);
    }
  } finally {
    if (!authenticated()) {
      state.value = undefined;
      mobileNavOpen.value = false;
      activeSection.value = "overview";
    }
    busy.value = false;
  }
}

async function refresh() {
  state.value = await request<Draft>("channels");
  await loadGroupsQuietly();
  bumpOverview();
}

function signIn() {
  run(async () => {
    await login(password.value);
    password.value = "";
    activeSection.value = readSectionFromHash();
    await refresh();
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

function openGuide(channel: Channel) {
  guideChannel.value = channel.id;
  guideEditor.value?.open(channel, state.value?.guide);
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
</script>

<template>
  <!-- 现代化居中登录页 -->
  <div v-if="!state" class="login-shell">
    <div class="login-glow" aria-hidden="true" />
    <form class="login-card" @submit.prevent="signIn">
      <div class="login-brand">
        <div class="brand-badge">
          <Monitor width="26" />
        </div>
        <div>
          <h1>家视 HomeTV</h1>
          <p>家庭电视服务维护后台</p>
        </div>
      </div>

      <label class="ht-field">
        <span class="ht-field-label">维护密码</span>
        <el-input
          v-model="password"
          placeholder="维护密码"
          type="password"
          show-password
          autocomplete="current-password"
          size="large"
          :prefix-icon="Lock"
        />
      </label>

      <el-button
        type="primary"
        native-type="submit"
        :loading="busy"
        :disabled="!password"
        size="large"
        class="login-submit"
        >登录</el-button
      >

      <p class="login-foot">仅限家庭可信维护网络使用 · 零广告 · 隐私安全</p>
    </form>
  </div>

  <!-- 现代化多菜单独立视图外壳 -->
  <div v-else class="app-shell">
    <!-- 移动端抽屉遮罩 -->
    <div
      v-if="mobileNavOpen"
      class="drawer-backdrop"
      @click="mobileNavOpen = false"
    />

    <!-- 左侧导航栏 -->
    <aside class="sidebar" :class="{ open: mobileNavOpen }">
      <div class="sidebar-top">
        <div class="sidebar-brand">
          <span class="sidebar-logo"><Monitor width="22" /></span>
          <div>
            <strong>家视</strong>
            <small>HomeTV 维护后台</small>
          </div>
        </div>
        <button
          type="button"
          class="mobile-close"
          aria-label="关闭导航"
          @click="mobileNavOpen = false"
        >
          <Close width="18" />
        </button>
      </div>

      <nav class="side-nav" aria-label="后台导航">
        <div v-for="group in navGroups" :key="group" class="nav-group">
          <div class="nav-group-label">{{ group }}</div>
          <button
            v-for="item in navItems.filter((i) => i.group === group)"
            :key="item.id"
            type="button"
            class="side-link"
            :class="{ active: activeSection === item.id }"
            @click="jumpTo(item.id)"
          >
            <component :is="item.icon" class="nav-icon" />
            <span class="nav-label">{{ item.label }}</span>
            <span
              v-if="item.id === 'channels'"
              class="nav-count"
              title="草稿频道数"
              >{{ state.channels.length }}</span
            >
            <span
              v-else-if="item.id === 'groups' && deviceGroups.length"
              class="nav-count"
              >{{ deviceGroups.length }}</span
            >
          </button>
        </div>
      </nav>

      <div class="sidebar-footer">
        <div class="version-mini">
          <span class="version-dot" :class="{ pending: hasUnpublished }" />
          <span>{{
            state.revision
              ? `公开 v${state.revision} · 草稿 v${state.version}`
              : `草稿 v${state.version} · 未发布`
          }}</span>
        </div>
        <button
          type="button"
          class="logout-btn"
          :disabled="busy"
          @click="run(logout)"
        >
          <SwitchButton width="16" />
          <span>退出</span>
        </button>
      </div>
    </aside>

    <!-- 右侧主内容区 -->
    <div class="workspace">
      <header class="topbar">
        <div class="topbar-left">
          <button
            type="button"
            class="mobile-trigger"
            aria-label="打开导航"
            @click="mobileNavOpen = true"
          >
            <MenuIcon width="20" />
          </button>
          <div class="breadcrumb">
            <span class="crumb-group">{{ currentNav.group }}</span>
            <span class="crumb-sep">/</span>
            <strong class="crumb-title">{{ currentNav.label }}</strong>
          </div>
        </div>

        <div class="topbar-right">
          <span
            class="ht-pill"
            :class="hasUnpublished ? 'ht-pill-warn' : 'ht-pill-ok'"
          >
            {{
              hasUnpublished
                ? `草稿 v${state.version} 待发布`
                : state.revision
                  ? `已发布 v${state.revision}`
                  : "尚未发布"
            }}
          </span>
          <el-button
            v-if="hasUnpublished && activeSection !== 'channels'"
            type="primary"
            size="small"
            :icon="Upload"
            :loading="busy"
            @click="publish"
            >发布配置</el-button
          >
        </div>
      </header>

      <main class="content">
        <OverviewPanel
          v-if="activeSection === 'overview'"
          :refresh-key="overviewKey"
          @expired="state = undefined"
          @navigate="jumpTo"
        />

        <ChannelsPanel
          v-else-if="activeSection === 'channels'"
          :draft="state"
          :busy="busy"
          :blank="blank"
          :run="run"
          @saved="applyDraft"
          @refresh="run(refresh)"
          @publish="publish"
          @open-guide="openGuide"
        />

        <Subscriptions
          v-else-if="activeSection === 'subscriptions'"
          :busy="busy"
          :version="state.version"
          :run="run"
          @saved="applyDraft"
        />

        <HealthPanel
          v-else-if="activeSection === 'health'"
          :draft-version="state.version"
          @expired="state = undefined"
          @changed="bumpOverview"
        />

        <MovieCatalogs
          v-else-if="activeSection === 'catalogs'"
          :draft="state"
          :busy="busy"
          :run="run"
          :blank="blank"
          @saved="applyDraft"
        />

        <GroupsPanel
          v-else-if="activeSection === 'groups'"
          id="section-groups"
          :global-channels="state.channels"
          @expired="state = undefined"
          @changed="(items) => (deviceGroups = items)"
          @deleted="loadGroupsQuietly"
        />

        <DevicePanel
          v-else-if="activeSection === 'devices'"
          :groups="deviceGroups"
          @expired="state = undefined"
          @changed="bumpOverview"
          @moved="loadGroupsQuietly"
        />

        <UpdatePublisher
          v-else-if="activeSection === 'updates'"
          :busy="busy"
          @publish="run"
          @changed="bumpOverview"
        />

        <DiagnosticsPanel
          v-else-if="activeSection === 'diagnostics'"
          @expired="state = undefined"
        />
      </main>
    </div>

    <GuideEditor ref="guideEditor" :busy="busy" @save="saveGuide" />
  </div>
</template>

<style scoped>
/* 登录页 */
.login-shell {
  min-height: 100vh;
  display: grid;
  place-items: center;
  padding: 24px 16px;
  position: relative;
  overflow: hidden;
  background:
    radial-gradient(circle at 20% 20%, rgba(37, 99, 235, 0.12), transparent 45%),
    radial-gradient(circle at 80% 80%, rgba(79, 70, 229, 0.1), transparent 45%),
    var(--ht-bg);
}

.login-glow {
  position: absolute;
  inset: 0;
  background-image: radial-gradient(rgba(15, 23, 42, 0.05) 1px, transparent 1px);
  background-size: 24px 24px;
  pointer-events: none;
}

.login-card {
  position: relative;
  width: min(400px, 100%);
  background: var(--ht-surface);
  border: 1px solid var(--ht-border);
  border-radius: 20px;
  padding: 34px 30px 28px;
  box-shadow: var(--ht-shadow-md);
  display: grid;
  gap: 20px;
}

.login-brand {
  display: flex;
  align-items: center;
  gap: 14px;
}

.brand-badge {
  width: 48px;
  height: 48px;
  border-radius: 14px;
  background: linear-gradient(135deg, #2563eb, #4f46e5);
  color: #fff;
  display: grid;
  place-items: center;
  box-shadow: 0 8px 20px -4px rgba(37, 99, 235, 0.45);
  flex-shrink: 0;
}

.login-brand h1 {
  margin: 0;
  font-size: 21px;
  font-weight: 700;
  color: var(--ht-text);
  letter-spacing: -0.02em;
}

.login-brand p {
  margin: 2px 0 0;
  font-size: 13px;
  color: var(--ht-text-muted);
}

.login-submit {
  width: 100%;
  font-weight: 600;
}

.login-foot {
  margin: 0;
  text-align: center;
  font-size: 12px;
  color: var(--ht-text-muted);
}

/* 主框架 */
.app-shell {
  min-height: 100vh;
  display: flex;
  background: var(--ht-bg);
}

.sidebar {
  position: fixed;
  inset: 0 auto 0 0;
  width: var(--ht-sidebar-width);
  background: linear-gradient(180deg, #0f172a 0%, #111c33 100%);
  color: #fff;
  display: flex;
  flex-direction: column;
  z-index: 40;
  border-right: 1px solid var(--ht-sidebar-border);
}

.sidebar-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 20px 18px 16px;
  border-bottom: 1px solid var(--ht-sidebar-border);
}

.sidebar-brand {
  display: flex;
  align-items: center;
  gap: 11px;
}

.sidebar-logo {
  width: 38px;
  height: 38px;
  border-radius: 10px;
  background: linear-gradient(135deg, #2563eb, #3b82f6);
  display: grid;
  place-items: center;
  color: #fff;
  box-shadow: 0 6px 14px -4px rgba(37, 99, 235, 0.55);
  flex-shrink: 0;
}

.sidebar-brand strong {
  display: block;
  font-size: 17px;
  font-weight: 700;
  line-height: 1.2;
}

.sidebar-brand small {
  display: block;
  font-size: 11.5px;
  color: #94a3b8;
  margin-top: 2px;
}

.mobile-close {
  display: none;
  border: 0;
  background: rgba(255, 255, 255, 0.08);
  color: #e2e8f0;
  width: 32px;
  height: 32px;
  border-radius: 8px;
  cursor: pointer;
  place-items: center;
}

.side-nav {
  flex: 1;
  overflow-y: auto;
  padding: 14px 12px;
  display: grid;
  gap: 16px;
  align-content: start;
}

.nav-group {
  display: grid;
  gap: 4px;
}

.nav-group-label {
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.06em;
  color: #64748b;
  padding: 4px 12px 4px;
  text-transform: uppercase;
}

.side-link {
  position: relative;
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  border: 0;
  background: transparent;
  color: var(--ht-sidebar-text);
  font: inherit;
  font-size: 14px;
  font-weight: 500;
  padding: 9px 12px;
  border-radius: 10px;
  cursor: pointer;
  text-align: left;
  transition:
    background 0.14s ease,
    color 0.14s ease;
}

.side-link:hover {
  background: var(--ht-sidebar-hover);
  color: #fff;
}

.side-link.active {
  background: var(--ht-sidebar-active);
  color: #fff;
  font-weight: 600;
}

.side-link.active::before {
  content: "";
  position: absolute;
  left: 0;
  top: 7px;
  bottom: 7px;
  width: 3px;
  border-radius: 0 3px 3px 0;
  background: #60a5fa;
}

.nav-icon {
  width: 17px;
  height: 17px;
  flex-shrink: 0;
  opacity: 0.85;
}

.side-link.active .nav-icon {
  opacity: 1;
  color: #93c5fd;
}

.nav-label {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.nav-count {
  font-size: 11.5px;
  font-variant-numeric: tabular-nums;
  padding: 1px 7px;
  border-radius: 999px;
  background: rgba(148, 163, 184, 0.16);
  color: #cbd5e1;
}

.side-link.active .nav-count {
  background: rgba(96, 165, 250, 0.25);
  color: #eff6ff;
}

.sidebar-footer {
  padding: 14px 12px 16px;
  border-top: 1px solid var(--ht-sidebar-border);
  display: grid;
  gap: 10px;
}

.version-mini {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0 10px;
  font-size: 12px;
  color: #94a3b8;
}

.version-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #10b981;
  flex-shrink: 0;
}

.version-dot.pending {
  background: #f59e0b;
  box-shadow: 0 0 0 3px rgba(245, 158, 11, 0.22);
}

.logout-btn {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  width: 100%;
  border: 1px solid rgba(148, 163, 184, 0.2);
  background: rgba(255, 255, 255, 0.04);
  color: #e2e8f0;
  padding: 9px 12px;
  border-radius: 10px;
  font: inherit;
  font-size: 13.5px;
  font-weight: 500;
  cursor: pointer;
  transition: background 0.14s ease;
}

.logout-btn:hover {
  background: rgba(255, 255, 255, 0.1);
}

/* 工作区与顶栏 */
.workspace {
  flex: 1;
  margin-left: var(--ht-sidebar-width);
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.topbar {
  position: sticky;
  top: 0;
  z-index: 20;
  height: 60px;
  padding: 0 28px;
  background: rgba(255, 255, 255, 0.86);
  backdrop-filter: blur(12px);
  border-bottom: 1px solid var(--ht-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.topbar-left,
.topbar-right {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.mobile-trigger {
  display: none;
  border: 1px solid var(--ht-border);
  background: var(--ht-surface);
  color: var(--ht-text);
  width: 36px;
  height: 36px;
  border-radius: 9px;
  cursor: pointer;
  place-items: center;
  flex-shrink: 0;
}

.breadcrumb {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 14px;
  min-width: 0;
}

.crumb-group {
  color: var(--ht-text-muted);
  white-space: nowrap;
}

.crumb-sep {
  color: var(--ht-border-strong);
}

.crumb-title {
  color: var(--ht-text);
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.content {
  flex: 1;
  padding: 26px 28px 44px;
  min-width: 0;
}

.drawer-backdrop {
  display: none;
}

/* 响应式：平板与手机改为抽屉导航，绝不横向溢出 */
@media (max-width: 960px) {
  .sidebar {
    transform: translateX(-100%);
    transition: transform 0.2s ease;
    width: min(272px, 84vw);
  }
  .sidebar.open {
    transform: translateX(0);
    box-shadow: 0 24px 48px rgba(15, 23, 42, 0.35);
  }
  .mobile-close {
    display: grid;
  }
  .mobile-trigger {
    display: grid;
  }
  .drawer-backdrop {
    display: block;
    position: fixed;
    inset: 0;
    background: rgba(15, 23, 42, 0.45);
    backdrop-filter: blur(2px);
    z-index: 35;
  }
  .workspace {
    margin-left: 0;
  }
  .topbar {
    padding: 0 14px;
  }
  .crumb-group,
  .crumb-sep {
    display: none;
  }
  .content {
    padding: 18px 14px 36px;
  }
}
</style>
