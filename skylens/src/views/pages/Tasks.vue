<script setup lang="ts">
import { ref, onUnmounted } from "vue";
import { Camera, Mic, Square, Send } from "lucide-vue-next";
import { useWorkspace } from "../../stores/workspace";
import { useCapture } from "../../stores/capture";
import Badge from "../../components/Badge.vue";
import Attachments from "../../components/Attachments.vue";
const s = useWorkspace(),
  c = useCapture(),
  pending = ref(false);
onUnmounted(c.stop);
async function submit() {
  if (!s.task) return;
  const body = {
    type: "submit",
    taskId: s.task.id,
    note: c.note,
    media: c.media,
    requestId: Array.from(crypto.getRandomValues(new Uint8Array(16)), (b) =>
      b.toString(16).padStart(2, "0"),
    ).join(""),
  };
  if (!s.online) {
    localStorage.setItem("skylens-pending", JSON.stringify(body));
    s.notify("전송 대기로 저장했습니다. 재연결 후 기기 화면에서 재전송하세요.");
    return;
  }
  pending.value = true;
  try {
    await s.action(body);
    c.note = "";
    c.media = [];
    s.notify("검토 요청이 책임자 화면에 반영되었습니다.");
  } catch (e) {
    s.notify(String(e));
  } finally {
    pending.value = false;
  }
}
function draft() {
  if (!c.note)
    c.note =
      "좌측 날개 외관 점검 중 표면 흔적을 관찰했습니다. 위치와 사진을 첨부하며 책임자 확인을 요청합니다.";
  s.notify("모의 AI 초안을 적용했습니다. 실제 음성·영상 분석 결과가 아닙니다.");
}
</script>
<template>
  <div class="work-grid">
    <section class="card task-list">
      <div class="card-heading">
        <h2>배정 작업</h2>
        <span class="muted"
          >{{
            s.state.tasks.filter((t) => t.assignee === s.user?.name).length
          }}건</span
        >
      </div>
      <button
        v-for="t in s.state.tasks.filter((t) => t.assignee === s.user?.name)"
        :key="t.id"
        :class="['task-choice', { selected: s.task?.id === t.id }]"
        @click="s.selected = t.id"
      >
        <span class="task-meta">{{ t.id }}<Badge :value="t.status" /></span>
        <h3>{{ t.title }}</h3>
        <p>{{ t.aircraft }} · {{ t.zone }}</p>
        <div class="progress"><i :style="{ width: t.progress + '%' }" /></div>
        <small>{{ t.assignee }} · {{ t.progress }}%</small>
      </button>
    </section>
    <section v-if="s.task" class="card work-detail">
      <div class="card-heading">
        <div>
          <span class="eyebrow teal"
            >{{ s.task.id }} / {{ s.task.aircraft }}</span
          >
          <h2>{{ s.task.title }}</h2>
        </div>
        <Badge :value="s.task.status" />
      </div>
      <div class="detail-body">
        <div class="stepper">
          <span class="done">1 작업 확인</span
          ><span class="current">2 현장 기록</span><span>3 책임자 검토</span>
        </div>
        <div class="info-row">
          <div>
            <small>점검 위치</small><strong>{{ s.task.zone }}</strong>
          </div>
          <div>
            <small>담당 정비사</small><strong>{{ s.task.assignee }}</strong>
          </div>
          <div>
            <small>연결 장치 · 모의</small><strong>SkyLens Glass 01</strong>
          </div>
        </div>
        <div class="callout">
          육안 관찰 기록 데모입니다. 실제 정비 절차·판정은 승인된 매뉴얼과
          권한자의 판단이 필요합니다.
        </div>
        <h3>현장 기록</h3>
        <textarea
          v-model="c.note"
          aria-label="현장 기록"
          placeholder="관찰한 위치와 상태를 기록하세요. 음성 녹음은 첨부로 저장됩니다."
        />
        <div class="capture-actions">
          <RouterLink class="btn secondary" to="/live"
            ><Camera :size="17" />사진 촬영</RouterLink
          ><button
            :class="['btn', c.recording ? 'danger' : 'secondary']"
            @click="c.toggleAudio"
          >
            <Square v-if="c.recording" :size="17" /><Mic v-else :size="17" />{{
              c.recording ? "녹음 종료" : "음성 녹음"
            }}</button
          ><button class="btn secondary" @click="draft">AI 초안 · 모의</button>
        </div>
        <Attachments :urls="c.media" /><button
          v-if="c.media.length"
          class="text-btn"
          @click="c.media = []"
        >
          첨부 모두 제외
        </button>
        <details>
          <summary>참고 근거 · 시연용 문서</summary>
          <p>
            SL-DEMO-01 / 외관 관찰 기록 예시 / 1쪽. 제조사 매뉴얼이 아니며 실제
            정비에 사용할 수 없습니다.
          </p>
          <RouterLink class="text-btn" to="/knowledge">문서 확인</RouterLink>
        </details>
        <div
          v-for="r in s.state.records.filter((r) => r.taskId === s.task?.id)"
          :key="r.id"
          class="record-history"
        >
          <Badge :value="r.status" />
          <p>{{ r.note }}</p>
          <strong v-if="r.feedback">책임자: {{ r.feedback }}</strong>
        </div>
        <div class="footer-actions">
          <span class="muted">초안은 이 기기에 자동 저장됩니다.</span
          ><button
            :disabled="!c.note.trim() || pending"
            class="btn primary"
            @click="submit"
          >
            <Send :size="17" />{{ pending ? "전송 중" : "검토 요청" }}
          </button>
        </div>
      </div>
    </section>
  </div>
</template>
