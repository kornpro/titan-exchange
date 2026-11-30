<script setup lang="ts">
import { ref, computed } from "vue";
import { Search, BookOpen, ShieldCheck, X } from "lucide-vue-next";
import { useWorkspace } from "../../stores/workspace";
import Badge from "../../components/Badge.vue";
const s = useWorkspace(),
  filter = ref(""),
  open = ref(false);
const records = computed(() =>
  s.state.records.filter((r) =>
    (
      r.note +
      r.taskId +
      s.state.tasks.find((t) => t.id === r.taskId)?.aircraft
    ).includes(filter.value),
  ),
);
</script>
<template>
  <div class="search">
    <Search :size="18" /><input
      v-model="filter"
      aria-label="기록 검색"
      placeholder="기체 번호, 작업 번호, 기록 내용 검색"
    />
  </div>
  <div class="knowledge-grid">
    <section class="card">
      <div class="card-heading">
        <h2>매뉴얼 라이브러리</h2>
        <BookOpen />
      </div>
      <div class="detail-body">
        <span class="badge">시연용 예시 문서</span>
        <h2>외관 관찰 기록 가이드</h2>
        <p class="muted">SL-DEMO-01 · v1.0 · 한국어</p>
        <p>관찰 위치, 사진과 메모를 한 기록으로 연결하는 화면 예시입니다.</p>
        <button class="btn secondary" @click="open = true">문서 열기</button>
      </div>
    </section>
    <section class="card">
      <div class="card-heading">
        <h2>AI 근거 확인</h2>
        <ShieldCheck />
      </div>
      <div class="detail-body">
        <h3>확인된 근거가 없습니다</h3>
        <p>
          실제 항공기 매뉴얼이 등록되지 않았습니다. 정비 방법이나 적합성에 대한
          답변을 생성하지 않습니다.
        </p>
        <span class="badge amber">전문가 확인 필요</span>
      </div>
    </section>
  </div>
  <section class="card">
    <div class="card-heading"><h2>작업 기록 이력</h2></div>
    <div v-for="r in records" :key="r.id" class="history-row">
      <div>
        <strong>{{ r.taskId }}</strong>
        <p>{{ r.note }}</p>
      </div>
      <Badge :value="r.status" />
    </div>
    <div v-if="!records.length" class="empty">조건에 맞는 기록이 없습니다.</div>
  </section>
  <div v-if="open" class="modal-backdrop" @click.self="open = false">
    <section
      role="dialog"
      aria-modal="true"
      aria-label="시연용 문서"
      class="modal"
    >
      <button class="icon-btn close" aria-label="닫기" @click="open = false">
        <X /></button
      ><span class="eyebrow teal">SL-DEMO-01 / PAGE 1</span>
      <h2>외관 관찰 기록 가이드</h2>
      <div class="callout">
        목업 화면 설명용 가상 문서입니다. 제조사 매뉴얼이나 정비 지침이
        아닙니다.
      </div>
      <h3>현장 기록에 포함할 정보</h3>
      <p>
        작업 번호, 기체 식별자, 관찰 위치, 관찰 시각, 사진과 작업자의 메모를
        함께 남깁니다.
      </p>
      <h3>책임자 확인</h3>
      <p>
        기록이 불명확하면 보완을 요청합니다. 기록 검토 완료는 정비 적합성 또는
        운항 허가를 뜻하지 않습니다.
      </p>
    </section>
  </div>
</template>
