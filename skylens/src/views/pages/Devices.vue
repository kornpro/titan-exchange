<script setup lang="ts">
import { ref, watch } from "vue";
import QRCode from "qrcode";
import { Smartphone, RefreshCw, Glasses } from "lucide-vue-next";
import { useWorkspace } from "../../stores/workspace";
const origin = location.origin;
const s = useWorkspace(),
  qr = ref(""),
  address = ref("");
watch(
  () => s.connect.urls,
  (urls) => {
    address.value = urls[0] || location.origin;
  },
  { immediate: true },
);
watch(
  address,
  (url) =>
    QRCode.toDataURL(url + "/login", {
      width: 220,
      margin: 2,
      color: { dark: "#102d46" },
    }).then((v) => (qr.value = v)),
  { immediate: true },
);
async function retry() {
  const saved = localStorage.getItem("skylens-pending");
  if (!saved) {
    s.notify("전송 대기 기록이 없습니다.");
    return;
  }
  try {
    await s.action(JSON.parse(saved));
    localStorage.removeItem("skylens-pending");
    s.notify("대기 기록을 전송했습니다.");
  } catch (e) {
    s.notify(String(e));
  }
}
</script>
<template>
  <div class="knowledge-grid">
    <section class="card">
      <div class="card-heading">
        <h2>휴대폰 · 태블릿 연결</h2>
        <Smartphone />
      </div>
      <div class="detail-body connection-guide">
        <img :src="qr" alt="휴대폰 접속 QR 코드" />
        <h3>
          {{
            s.connect.cloud ? "QR로 접속하세요" : "같은 Wi-Fi에서 스캔하세요"
          }}
        </h3>
        <p>
          {{
            s.connect.cloud
              ? "인터넷에 연결된 휴대폰이나 태블릿에서 접속할 수 있습니다."
              : "노트북과 휴대폰을 같은 공유기에 연결하세요."
          }}
        </p>
        <label
          >접속 주소<select v-model="address">
            <option
              v-for="url in s.connect.urls.length ? s.connect.urls : [origin]"
              :key="url"
            >
              {{ url }}
            </option>
          </select></label
        ><a class="url" :href="address">{{ address }}</a>
        <div v-if="!s.connect.secure" class="callout">
          현재 HTTP 실행 중입니다. 휴대폰 촬영·녹음에는 인증서 준비 후 HTTPS
          재시작이 필요합니다.
        </div>
        <p v-if="!s.connect.cloud" class="muted">
          아이폰 Chrome: 인증서 설치 후 전체 신뢰 활성화.<br />안드로이드
          Chrome: 시연용 CA 인증서 설치.<br />최초 카메라·마이크 권한을
          허용하세요.
        </p>
        <span v-if="!s.connect.cloud" class="badge"
          >인증서 설치는 기기 소유자가 직접 진행</span
        >
        <p v-else class="muted">
          별도 인증서 설치 없이 접속합니다. 촬영·녹음 시 카메라와 마이크 권한을
          허용하세요.
        </p>
      </div>
    </section>
    <section class="card">
      <div class="card-heading">
        <h2>기기와 동기화</h2>
        <RefreshCw />
      </div>
      <div class="detail-body">
        <div class="device-tile">
          <Glasses :size="32" />
          <div>
            <strong>SkyLens Glass 01</strong>
            <p>시연용 가상 안경 · 배터리 86%</p>
          </div>
        </div>
        <div class="device-metrics">
          <div>
            <small>서버 연결</small
            ><strong>{{ s.online ? "연결됨" : "연결 대기" }}</strong>
          </div>
          <div>
            <small>공유 상태 버전</small><strong>{{ s.state.revision }}</strong>
          </div>
        </div>
        <h3>전송 대기 기록</h3>
        <p class="muted">
          서버 연결이 끊긴 상태에서 요청한 기록은 현재 기기에 보관됩니다. 재연결
          후 전송하세요. 오프라인 사진·녹음 업로드는 지원하지 않습니다.
        </p>
        <button class="btn secondary" @click="retry">
          <RefreshCw :size="16" />대기 기록 재전송
        </button>
        <div class="callout">
          로그인한 계정만 접속할 수 있으며, 계정 역할에 따라 작업 권한이
          달라집니다. 이 목업에서는 가상 데이터만 사용하세요.
        </div>
      </div>
    </section>
  </div>
</template>
