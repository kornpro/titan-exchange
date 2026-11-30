<script setup lang="ts">
import { ref, computed } from "vue";
import {
  Plane,
  Smartphone,
  Tablet,
  Monitor,
  ShieldCheck,
  Eye,
  EyeOff,
  LockKeyhole,
  UserRound,
} from "lucide-vue-next";
import { useRouter } from "vue-router";
import { useWorkspace, roleNames, type Role } from "../../stores/workspace";
import Aircraft from "../../components/Aircraft.vue";
const s = useWorkspace(),
  router = useRouter();
const roles: Role[] = ["field", "lead", "admin"];
const icons = [Smartphone, Tablet, Monitor];
const selected = ref<Role>("field"),
  username = ref(""),
  password = ref(""),
  busy = ref(false),
  error = ref(""),
  show = ref(false);
const hint = computed(
  () =>
    ({ field: "mechanic", lead: "supervisor", admin: "admin" })[selected.value],
);
function choose(role: Role) {
  selected.value = role;
  username.value = "";
  password.value = "";
  error.value = "";
}
async function login() {
  if (busy.value) return;
  busy.value = true;
  error.value = "";
  try {
    await s.login(username.value.trim(), password.value, selected.value);
    password.value = "";
    router.replace(s.home);
  } catch (e) {
    error.value = e instanceof Error ? e.message : "로그인하지 못했습니다.";
  } finally {
    busy.value = false;
  }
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
      <p class="muted">계정으로 로그인하고 담당 업무를 시작하세요.</p>
      <div class="login-tabs" role="group" aria-label="로그인 구분">
        <button
          v-for="(role, i) in roles"
          :key="role"
          type="button"
          :aria-pressed="selected === role"
          :class="{ active: selected === role }"
          @click="choose(role)"
        >
          <component :is="icons[i]" :size="20" />{{ roleNames[role] }}
        </button>
      </div>
      <form class="login-form" @submit.prevent="login">
        <h3>{{ roleNames[selected] }} 로그인</h3>
        <label for="username">아이디</label>
        <div class="login-input">
          <UserRound :size="18" /><input
            id="username"
            v-model="username"
            autocomplete="username"
            autocapitalize="none"
            spellcheck="false"
            :placeholder="hint"
            required
            :disabled="busy"
          />
        </div>
        <label for="password">비밀번호</label>
        <div class="login-input">
          <LockKeyhole :size="18" /><input
            id="password"
            v-model="password"
            :type="show ? 'text' : 'password'"
            autocomplete="current-password"
            placeholder="비밀번호를 입력하세요"
            required
            :disabled="busy"
          /><button
            type="button"
            class="icon-btn"
            :aria-label="show ? '비밀번호 숨기기' : '비밀번호 표시'"
            @click="show = !show"
          >
            <EyeOff v-if="show" :size="18" /><Eye v-else :size="18" />
          </button>
        </div>
        <p v-if="error" class="login-error" role="alert">{{ error }}</p>
        <button class="btn primary login-submit" type="submit" :disabled="busy">
          {{ busy ? "로그인 중…" : roleNames[selected] + " 로그인" }}
        </button>
      </form>
      <div class="demo-note">
        <ShieldCheck :size="18" /><span
          >계정의 권한에 맞는 업무 화면으로 연결됩니다.<br />시연 계정 정보는
          노트북의 로컬 계정 안내 파일에서 확인하세요.</span
        >
      </div>
    </main>
  </div>
</template>
