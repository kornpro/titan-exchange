(() => {
  "use strict";

  const page = document.querySelector('meta[name="analytics-page"]')?.content;
  const token = document.querySelector('meta[name="csrf-token"]')?.content;
  const header = document.querySelector('meta[name="csrf-header"]')?.content;
  if (!page || !token || !header) return;

  // 재시도할 때도 같은 사건 ID와 발생 시각을 보냅니다.
  const body = JSON.stringify({
    eventId: crypto.randomUUID(),
    occurredAt: new Date().toISOString(),
    page
  });

  function publish() {
    return fetch("/trade/api/analytics/events", {
      method: "POST",
      headers: { "Content-Type": "application/json", [header]: token },
      body
    });
  }

  async function send() {
    try {
      const response = await publish();
      if (response.status === 503) {
        setTimeout(() => publish().catch(() => {}), 1000);
      }
    } catch (_) {
      // 행동 수집 실패로 거래 화면을 막지 않습니다.
      // 영구 전달 보장은 서버의 업무 Outbox에만 적용합니다.
    }
  }

  send();
})();
