<script setup lang="ts">
import { ref, nextTick, onUnmounted } from "vue";
import { Camera, Mic, Glasses } from "lucide-vue-next";
import { useWorkspace } from "../../stores/workspace";
import { useCapture } from "../../stores/capture";
import Aircraft from "../../components/Aircraft.vue";
import Attachments from "../../components/Attachments.vue";
const s = useWorkspace(),
  c = useCapture(),
  connected = ref(true),
  video = ref<HTMLVideoElement>(),
  stream = ref<MediaStream>();
async function camera() {
  try {
    if (!navigator.mediaDevices)
      throw Error(
        "카메라는 신뢰된 HTTPS에서 사용할 수 있습니다. 기기 · 접속 안내를 확인하세요.",
      );
    stream.value = await navigator.mediaDevices.getUserMedia({
      video: { facingMode: "environment" },
      audio: false,
    });
    await nextTick();
    if (video.value) video.value.srcObject = stream.value;
  } catch (e) {
    s.notify(String(e));
  }
}
function photo() {
  if (!stream.value) {
    camera();
    return;
  }
  if (!video.value?.videoWidth) return;
  const canvas = document.createElement("canvas");
  canvas.width = video.value.videoWidth;
  canvas.height = video.value.videoHeight;
  canvas.getContext("2d")!.drawImage(video.value, 0, 0);
  canvas.toBlob(
    (b) => {
      if (b) c.upload(b);
    },
    "image/jpeg",
    0.8,
  );
}
function stop() {
  stream.value?.getTracks().forEach((t) => t.stop());
  stream.value = undefined;
}
onUnmounted(() => {
  stop();
  c.stop();
});
</script>
<template>
  <div class="work-grid">
    <section class="card">
      <div class="card-heading">
        <div>
          <h2>정비사 시야</h2>
          <p>{{ s.task?.aircraft }} · {{ s.task?.zone }}</p>
        </div>
        <span class="badge">{{
          stream ? "실제 카메라" : "안경 시뮬레이터"
        }}</span>
      </div>
      <div class="viewfinder">
        <video v-if="stream" ref="video" autoplay playsinline muted /><template
          v-else
          ><Aircraft />
          <div class="view-cross" />
          <span class="view-label"
            >SKYLENS GLASS 01 · SAMPLE VIEW</span
          ></template
        ><span class="view-status">{{
          stream
            ? "CAMERA"
            : connected
              ? "SIMULATED · CONNECTED"
              : "SIMULATED · DISCONNECTED"
        }}</span>
      </div>
      <div class="detail-body">
        <div class="capture-actions">
          <button class="btn primary" @click="photo">
            <Camera :size="17" />{{
              stream ? "사진 저장" : "카메라 시작"
            }}</button
          ><button
            :class="['btn', c.recording ? 'danger' : 'secondary']"
            @click="c.toggleAudio"
          >
            <Mic :size="17" />{{
              c.recording ? "녹음 종료" : "음성 녹음"
            }}</button
          ><button v-if="stream" class="btn secondary" @click="stop">
            카메라 종료
          </button>
        </div>
        <p class="muted">
          이 화면을 연 기기의 카메라입니다. 저장한 사진·녹음은 검토 요청 후 다른
          기기에서도 확인할 수 있습니다.
        </p>
        <button class="text-btn" @click="connected = !connected">
          안경 연결 {{ connected ? "끊김" : "복구" }} 시뮬레이션
        </button>
      </div>
    </section>
    <section class="card">
      <div class="card-heading">
        <h2>작업 컨텍스트</h2>
        <Glasses />
      </div>
      <div class="detail-body">
        <span class="eyebrow teal">{{ s.task?.id }}</span>
        <h2>{{ s.task?.title }}</h2>
        <p>{{ s.task?.aircraft }} / {{ s.task?.assignee }}</p>
        <div class="device-metrics">
          <div>
            <small>안경 연결 · 모의</small
            ><strong>{{ connected ? "연결됨" : "연결 끊김" }}</strong>
          </div>
          <div><small>배터리 · 모의</small><strong>86%</strong></div>
        </div>
        <h3>이 기기에서 추가한 첨부</h3>
        <Attachments :urls="c.media" /><RouterLink
          class="btn primary"
          to="/tasks"
          >기록 작성으로 이동</RouterLink
        >
        <div class="callout">
          AI 분석·안경 상태는 시뮬레이션입니다. 촬영·녹음은 실제 브라우저
          기능입니다. 기기 간 실시간 영상 중계는 후속 단계입니다.
        </div>
      </div>
    </section>
  </div>
</template>
