<script setup lang="ts">
import { computed } from "vue";
import { useRouter } from "vue-router";
import {
  Plane,
  ClipboardList,
  Clock,
  ShieldCheck,
  Activity,
  ChevronRight,
} from "lucide-vue-next";
import { useWorkspace } from "../../stores/workspace";
import Aircraft from "../../components/Aircraft.vue";
import Badge from "../../components/Badge.vue";
import type { Task } from "../../services/api";
const s = useWorkspace(),
  router = useRouter();
const stats = computed(() => [
  {
    label: "관리 항공기",
    value: s.state.tasks.length,
    sub: "서울 정비센터 · 가상 기체",
    icon: Plane,
  },
  {
    label: "진행 중 작업",
    value: s.state.tasks.filter((t) => t.progress > 0 && t.progress < 100)
      .length,
    sub: "현장 작업 실시간 반영",
    icon: ClipboardList,
  },
  {
    label: "검토 대기",
    value: s.waiting,
    sub: "책임자 확인이 필요합니다",
    icon: Clock,
  },
  {
    label: "기록 검토 완료",
    value: s.state.records.filter((r) => r.status === "검토 완료").length,
    sub: "운항 승인과 별개",
    icon: ShieldCheck,
  },
]);
function select(t: Task) {
  s.selected = t.id;
  router.push("/tasks");
}
</script>
<template>
  <div class="stats">
    <div v-for="stat in stats" :key="stat.label" class="stat">
      <span>{{ stat.label }}<component :is="stat.icon" :size="18" /></span
      ><strong
        >{{ String(stat.value).padStart(2, "0")
        }}<small>{{
          stat.label === "관리 항공기" ? "대" : "건"
        }}</small></strong
      >
      <p>{{ stat.sub }}</p>
    </div>
  </div>
  <div class="dashboard-grid">
    <section class="card hangar">
      <div class="card-heading">
        <div>
          <h2>격납고 현황</h2>
          <p>HANGAR A · 항공기 점검 위치</p>
        </div>
        <span class="badge teal-badge">현장 워크스페이스</span>
      </div>
      <div class="hangar-stage">
        <div class="grid-label">BAY 01 / HL8201</div>
        <Aircraft />
        <div class="stage-caption">
          <span><i />점검 위치 표시</span><span>가상 기체 도식</span>
        </div>
      </div>
      <div class="aircraft-strip">
        <button v-for="t in s.state.tasks" :key="t.id" @click="select(t)">
          <Plane :size="19" /><span
            ><strong>{{ t.aircraft }}</strong
            ><small>{{ t.model }}</small></span
          ><span class="strip-status">{{ t.status }}</span>
        </button>
      </div>
    </section>
    <section class="card activity">
      <div class="card-heading">
        <div>
          <h2>현장의 업데이트</h2>
          <p>기기 간 실시간 공유</p>
        </div>
        <Activity :size="19" />
      </div>
      <div class="timeline">
        <div v-if="!s.state.events.length" class="event">
          <span class="event-dot" />
          <div>
            <strong>SkyLens 시연 환경 준비 완료</strong
            ><small>첫 기록을 기다리고 있습니다</small>
          </div>
        </div>
        <div v-for="e in s.state.events.slice(0, 5)" :key="e.id" class="event">
          <span class="event-dot" />
          <div>
            <strong>{{ e.text }}</strong
            ><small>{{
              new Date(e.time).toLocaleTimeString("ko-KR", {
                hour: "2-digit",
                minute: "2-digit",
              })
            }}</small>
          </div>
        </div>
      </div>
      <div class="insight">
        <span class="eyebrow">FIELD NOTE</span>
        <h3>좋은 기록이<br />다음 점검의 근거가 됩니다.</h3>
        <p>촬영부터 검토까지,<br />하나의 작업 안에서 연결하세요.</p>
        <RouterLink to="/tasks">점검 작업 보기</RouterLink>
      </div>
    </section>
  </div>
  <section class="card">
    <div class="card-heading">
      <h2>오늘의 점검 작업</h2>
      <RouterLink class="text-btn" to="/tasks">전체 보기</RouterLink>
    </div>
    <div class="table-scroll">
      <table>
        <thead>
          <tr>
            <th>항공기 / 작업</th>
            <th>담당자</th>
            <th>진행률</th>
            <th>상태</th>
            <th />
          </tr>
        </thead>
        <tbody>
          <tr v-for="t in s.state.tasks" :key="t.id">
            <td>
              <strong>{{ t.aircraft }}</strong
              ><small>{{ t.title }}</small>
            </td>
            <td>{{ t.assignee }}</td>
            <td>
              <div class="table-progress">
                <div class="progress">
                  <i :style="{ width: t.progress + '%' }" />
                </div>
                {{ t.progress }}%
              </div>
            </td>
            <td><Badge :value="t.status" /></td>
            <td>
              <button
                class="icon-btn"
                :aria-label="t.id + ' 열기'"
                @click="select(t)"
              >
                <ChevronRight :size="16" />
              </button>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </section>
</template>
