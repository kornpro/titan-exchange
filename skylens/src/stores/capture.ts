import { defineStore } from "pinia";
import { ref, computed, watch } from "vue";
import { api } from "../services/api";
import { useWorkspace } from "./workspace";
export const useCapture = defineStore("capture", () => {
  const drafts = ref<Record<string, { note: string; media: string[] }>>(
    JSON.parse(localStorage.getItem("skylens-drafts") || "{}"),
  );
  function current() {
    const id = useWorkspace().selected;
    return drafts.value[id] || (drafts.value[id] = { note: "", media: [] });
  }
  const media = computed({
    get: () => current().media,
    set: (v) => (current().media = v),
  });
  const note = computed({
    get: () => current().note,
    set: (v) => (current().note = v),
  });
  watch(
    drafts,
    (value) => localStorage.setItem("skylens-drafts", JSON.stringify(value)),
    { deep: true },
  );
  const recording = ref(false);
  let recorder: MediaRecorder | undefined;
  let timer: ReturnType<typeof setTimeout>;
  async function upload(blob: Blob) {
    const target = current();
    try {
      const data = await api.upload(blob);
      target.media.push(data.url);
      useWorkspace().notify(
        "첨부를 저장했습니다. 기록과 함께 검토 요청하세요.",
      );
    } catch (e) {
      useWorkspace().notify(String(e));
    }
  }
  async function toggleAudio() {
    if (recording.value) {
      stop();
      return;
    }
    let audio: MediaStream | undefined;
    try {
      if (!navigator.mediaDevices)
        throw Error("녹음에는 신뢰된 HTTPS가 필요합니다.");
      audio = await navigator.mediaDevices.getUserMedia({ audio: true });
      const mime = ["audio/webm", "audio/mp4", "audio/ogg"].find((t) =>
        MediaRecorder.isTypeSupported(t),
      );
      if (!mime) throw Error("지원되는 녹음 형식이 없습니다.");
      recorder = new MediaRecorder(audio, { mimeType: mime });
      const chunks: BlobPart[] = [];
      recorder.ondataavailable = (e) => chunks.push(e.data);
      recorder.onstop = () => {
        clearTimeout(timer);
        audio?.getTracks().forEach((t) => t.stop());
        recording.value = false;
        upload(new Blob(chunks, { type: mime }));
      };
      recorder.start();
      recording.value = true;
      timer = setTimeout(stop, 60000);
    } catch (e) {
      audio?.getTracks().forEach((t) => t.stop());
      useWorkspace().notify(String(e));
    }
  }
  function stop() {
    if (recorder?.state === "recording") recorder.stop();
  }
  return { media, note, recording, upload, toggleAudio, stop };
});
