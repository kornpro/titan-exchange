<script setup lang="ts">
import { ref, computed } from "vue";
import { useRoute, useRouter } from "vue-router";
import {
  Plane,
  LayoutDashboard,
  ClipboardList,
  Glasses,
  BookOpen,
  Radio,
  ShieldCheck,
  Wifi,
  WifiOff,
  LogOut,
  Menu,
  ChevronRight,
  Link,
} from "lucide-vue-next";
import { useWorkspace, roleNames } from "../../stores/workspace";
const s = useWorkspace(),
  route = useRoute(),
  router = useRouter(),
  menu = ref(false);
const navs = [
  ["dashboard", "운영 대시보드", LayoutDashboard],
  ["tasks", "점검 작업", ClipboardList],
  ["live", "현장 연결", Radio],
  ["review", "기록 검토", ShieldCheck],
  ["knowledge", "매뉴얼 라이브러리", BookOpen],
  ["devices", "기기 · 접속", Glasses],
] as const;
const visibleNavs = computed(() =>
  navs.filter(([key]) =>
    s.role === "field"
      ? !["dashboard", "review"].includes(key)
      : !["tasks", "live"].includes(key),
  ),
);
const title = computed(
  () => navs.find((n) => route.path === "/" + n[0])?.[1] || "SkyLens",
);
async function logout() {
  await s.logout();
  location.assign("/login");
}
</script>
<template>
  <div class="shell">
    <aside :class="['sidebar', { open: menu }]">
      <RouterLink class="brand" to="/dashboard"
        ><span class="brand-mark"><Plane /></span>SKYLENS</RouterLink
      >
      <div class="workspace">
        <span class="workspace-logo">S</span>
        <div>서울 정비센터<small>항공 현장 워크스페이스</small></div>
      </div>
      <span class="nav-label">WORKSPACE</span>
      <nav>
        <RouterLink
          v-for="[key, label, Icon] in visibleNavs"
          :key="key"
          :to="'/' + key"
          @click="menu = false"
          ><component :is="Icon" :size="19" />{{ label
          }}<b v-if="key === 'review' && s.waiting">{{
            s.waiting
          }}</b></RouterLink
        >
      </nav>
      <div class="sidebar-bottom">
        <div class="local-card">
          <Wifi :size="18" /><strong>로컬 데모 환경</strong
          ><small
            >AI·안경 상태는 시뮬레이션<br />실제 정비 판정용이 아닙니다</small
          >
        </div>
        <button class="profile" @click="logout">
          <span class="avatar">{{
            s.role === "field" ? "김" : s.role === "lead" ? "박" : "운"
          }}</span><span
            >{{ s.role ? roleNames[s.role] : "" }}<small>로그아웃</small></span
          ><LogOut :size="17" />
        </button>
      </div>
    </aside>
    <div class="main">
      <header>
        <button
          class="mobile-menu icon-btn"
          aria-label="메뉴"
          @click="menu = !menu"
        >
          <Menu />
        </button>
        <div class="breadcrumb">
          워크스페이스 <ChevronRight :size="14" /><strong>{{ title }}</strong>
        </div>
        <div class="header-right">
          <span :class="['connection', { offline: !s.online }]"
            ><Wifi v-if="s.online" :size="14" /><WifiOff v-else :size="14" />{{
              s.online ? "실시간 연결" : "재연결 중"
            }}</span
          ><span class="demo-pill">DEMO</span>
        </div>
      </header>
      <main class="content">
        <div class="page-title">
          <div>
            <span class="eyebrow teal">{{
              route.path === "/dashboard"
                ? "OPERATIONS OVERVIEW"
                : "SKYLENS WORKSPACE"
            }}</span>
            <h1>{{ title }}</h1>
            <p>
              {{
                route.path === "/dashboard"
                  ? "현장과 팀의 모든 연결을 한눈에 확인하세요."
                  : "현장의 기록을 연결하고, 근거를 함께 확인합니다."
              }}
            </p>
          </div>
          <RouterLink class="btn secondary" to="/devices"
            ><Link :size="16" />기기 연결</RouterLink
          >
        </div>
        <RouterView />
        <footer class="page-footer">
          <span>SKYLENS / CONNECTED AVIATION</span
          ><span>항공 현장 시연 · 실제 정비 시스템 아님</span>
        </footer>
      </main>
    </div>
  </div>
</template>
