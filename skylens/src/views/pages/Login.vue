<script setup lang="ts">
import {
  Plane,
  Smartphone,
  Tablet,
  Monitor,
  ChevronRight,
  ShieldCheck,
} from "lucide-vue-next";
import { useRouter } from "vue-router";
import { useWorkspace, roleNames, type Role } from "../../stores/workspace";
import Aircraft from "../../components/Aircraft.vue";
const s = useWorkspace(),
  router = useRouter();
const roles: Role[] = ["field", "lead", "admin"];
const icons = [Smartphone, Tablet, Monitor];
function login(role: Role) {
  s.login(role);
  router.push(
    role === "field" ? "/tasks" : role === "lead" ? "/review" : "/dashboard",
  );
}
</script>
<template>
  <div class="login">
    <div class="login-story">
      <a class="brand"
        ><span class="brand-mark"><Plane /></span>SKYLENS</a
      >
      <div class="story-copy">
        <span class="eyebrow">CONNECTED AVIATION</span>
        <h1>현장의 시선이,<br />팀의 지식으로.</h1>
        <p>
          보고, 기록하고, 함께 확인하는 항공 현장.<br />SkyLens와 새로운 점검
          경험을 시작하세요.
        </p>
      </div>
      <Aircraft />
      <div class="story-foot">FIELD INTELLIGENCE / HUMAN DECISIONS</div>
    </div>
    <main class="login-panel">
      <span class="eyebrow teal">SKYLENS WORKSPACE</span>
      <h2>오늘의 현장에 연결하세요</h2>
      <p class="muted">시연할 역할을 선택하면 업무 화면으로 이동합니다.</p>
      <div class="role-options">
        <button v-for="(role, i) in roles" :key="role" @click="login(role)">
          <span class="role-icon"><component :is="icons[i]" /></span
          ><span
            ><strong>{{ roleNames[role] }}</strong
            ><small>{{
              [
                "점검 수행 · 사진과 음성 기록",
                "작업 배정 · 현장 기록 검토",
                "항공기 현황 · 운영 관리",
              ][i]
            }}</small></span
          ><ChevronRight :size="18" />
        </button>
      </div>
      <div class="demo-note">
        <ShieldCheck :size="18" /><span
          >로컬 시연 전용 · 가상 항공기 데이터<br />역할 선택은 데모 진입이며
          실제 사용자 인증이 아닙니다.</span
        >
      </div>
    </main>
  </div>
</template>
