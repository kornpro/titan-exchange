<script setup lang="ts">
import { reactive } from "vue";
import { ShieldCheck } from "lucide-vue-next";
import { useWorkspace } from "../../stores/workspace";
import Badge from "../../components/Badge.vue";
import Attachments from "../../components/Attachments.vue";
import type { RecordItem } from "../../services/api";
const s = useWorkspace(),
  feedback = reactive<Record<string, string>>({});
async function review(r: RecordItem, decision: string) {
  try {
    await s.action({
      type: "review",
      taskId: r.taskId,
      recordId: r.id,
      decision,
      feedback: feedback[r.id] || "",
    });
    s.notify(decision + " 처리했습니다.");
  } catch (e) {
    s.notify(String(e));
  }
}
function assign(taskId: string, event: Event) {
  s.action({
    type: "assign",
    taskId,
    assignee: (event.target as HTMLSelectElement).value,
  }).catch((e) => s.notify(String(e)));
}
</script>
<template>
  <section class="card">
    <div class="card-heading">
      <div>
        <h2>팀 작업 배정</h2>
        <p>모든 기기에 변경 사항이 반영됩니다.</p>
      </div>
    </div>
    <div class="assignments">
      <div v-for="t in s.state.tasks" :key="t.id">
        <span
          ><strong>{{ t.aircraft }}</strong
          ><small>{{ t.title }}</small></span
        ><select
          :aria-label="t.id + ' 담당자'"
          :value="t.assignee"
          @change="assign(t.id, $event)"
        >
          <option v-for="name in ['김지훈', '박서연', '이준호']" :key="name">
            {{ name }}
          </option>
        </select>
      </div>
    </div>
  </section>
  <div class="section-title">
    <h2>현장 기록 검토</h2>
    <span class="muted">대기 {{ s.waiting }}건</span>
  </div>
  <div v-if="!s.state.records.length" class="card empty">
    <ShieldCheck :size="40" />
    <h2>새로운 현장 기록을 기다립니다</h2>
    <p>휴대폰의 점검 작업에서 검토를 요청하면 이곳에 나타납니다.</p>
    <RouterLink class="btn primary" to="/tasks">점검 기록 작성</RouterLink>
  </div>
  <section v-for="r in s.state.records" :key="r.id" class="card review-card">
    <div class="card-heading">
      <div>
        <span class="eyebrow teal">{{ r.taskId }}</span>
        <h2>
          {{ s.state.tasks.find((t) => t.id === r.taskId)?.aircraft }} · 관찰
          기록
        </h2>
      </div>
      <Badge :value="r.status" />
    </div>
    <div class="detail-body">
      <p class="record-text">{{ r.note }}</p>
      <Attachments :urls="r.media" />
      <p v-if="r.feedback">검토 의견: {{ r.feedback }}</p>
      <template v-if="r.status === '검토 대기'">
        <textarea
          v-model="feedback[r.id]"
          aria-label="검토 의견"
          placeholder="보완 요청 시 필요한 내용을 입력하세요."
        />
        <div class="footer-actions">
          <span class="muted">기록 검토이며 운항 승인이 아닙니다.</span>
          <div class="capture-actions">
            <button class="btn secondary" @click="review(r, '보완 요청')">
              보완 요청</button
            ><button class="btn primary" @click="review(r, '검토 완료')">
              검토 완료
            </button>
          </div>
        </div></template
      >
    </div>
  </section>
</template>
