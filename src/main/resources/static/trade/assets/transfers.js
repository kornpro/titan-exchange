"use strict";
const element = (id) => document.getElementById(id);
const pendingKey = "titan-withdrawal:" + document.body.dataset.customer;
let pending = null;
let busy = false;
try {
  pending = JSON.parse(sessionStorage.getItem(pendingKey));
} catch (_) { /* 저장소를 사용할 수 없으면 현재 페이지 메모리에서 유지합니다. */ }
const stateNames = {
  REQUESTED: "승인 대기", APPROVED: "승인 완료", SENDING: "전송 중",
  UNKNOWN: "전송 결과 확인 중", BROADCAST: "전파 완료·확정 대기", CONFIRMED: "확정 완료",
  CANCELED: "취소 완료", REJECTED: "거절", FAILED: "실패", OBSERVED: "입금 관찰",
  CREDITED: "잔고 반영 완료", HELD: "확인 보류", DETECTED: "입금 감지·확정 대기", REVIEW_REQUIRED: "운영자 확인 필요",
};
const messages = {
  WITHDRAWAL_ADDRESS_NOT_ALLOWED: "OTP·출금 허용 주소 화면에서 자산·네트워크·주소·메모를 등록해 주세요.",
  WITHDRAWAL_ADDRESS_WAITING: "등록한 주소의 대기 시간이 끝나지 않았습니다. 주소 보안 화면에서 사용 가능 시각을 확인하세요.",
  COMPLIANCE_IDENTITY_REQUIRED: "고객 확인 심사가 필요합니다. 승인 후 같은 요청을 다시 보내세요.",
  COMPLIANCE_REVIEW_REQUIRED: "출금 심사가 필요합니다. 승인 후 같은 요청을 다시 보내세요.",
  COMPLIANCE_BLOCKED: "신규 거래 접수가 보류된 계정입니다. 담당자 확인이 필요합니다.",
  WITHDRAWAL_REQUESTED: "출금 신청이 접수됐습니다. 최신 내역에서 예약 수량과 상태를 확인하세요.",
  WITHDRAWAL_CANCELED: "출금을 취소했습니다. 최신 내역과 잔고를 확인하세요.",
  WITHDRAWAL_STATE_CONFLICT: "현재 상태에서는 취소할 수 없습니다. 최신 내역을 확인하세요.",
  WITHDRAWAL_DISABLED: "출금이 허용되지 않은 자산입니다.",
  INVALID_WITHDRAWAL_AMOUNT: "출금 최소·최대 수량과 소수 자릿수를 확인하세요.",
  INSUFFICIENT_BALANCE: "수수료를 포함한 출금 가능 잔고가 부족합니다.",
};
function show(message) { element("transfer-status").textContent = message; }
function controls() {
  element("submit-withdrawal").disabled = busy || !!pending;
  element("retry-transfer").hidden = !pending;
  element("retry-transfer").disabled = busy;
  document.querySelectorAll("[data-cancel-withdrawal]").forEach(button => {
    button.disabled = busy || !!pending;
  });
}
function save(value) {
  pending = value;
  try {
    if (value) sessionStorage.setItem(pendingKey, JSON.stringify(value));
    else sessionStorage.removeItem(pendingKey);
  } catch (_) {}
  controls();
}
async function request(url, body) {
  const headers = {"Content-Type": "application/json"};
  if (body) headers[document.querySelector('meta[name="csrf-header"]').content] =
      document.querySelector('meta[name="csrf-token"]').content;
  const response = await fetch(url, {
    method: body ? "POST" : "GET", headers, cache: "no-store",
    body: body ? JSON.stringify(body) : undefined, signal: AbortSignal.timeout(10000),
  });
  return {status: response.status, body: await response.json().catch(() => ({}))};
}
function complete(body) {
  show((messages[body.code] ?? "처리 결과: " + body.code) + " · 요청 번호 " + pending.body.requestId);
  save(null);
}
async function send() {
  if (!pending || busy) return;
  busy = true;
  controls();
  try {
    const result = await request(pending.url, pending.body);
    if (result.status === 202 || result.status >= 500) {
      show("결과 확인 중입니다. 요청 번호를 유지합니다: " + pending.body.requestId);
    } else if (result.status === 403 && result.body.code?.startsWith("WITHDRAWAL_ADDRESS_")) {
      // 접수 전 명시적 거절이므로 주소를 수정해 새 신청을 할 수 있습니다.
      show(messages[result.body.code] ?? result.body.code);
      save(null);
    } else if (result.status === 403 && messages[result.body.code]) {
      show(messages[result.body.code]);
    } else if (result.status === 401 || result.status === 403) {
      show("다시 로그인하거나 출금 권한을 확인하세요. 요청 번호는 유지됩니다.");
    } else if (result.status === 400) {
      show("입력 형식을 확인하세요.");
      save(null);
    } else if (result.body.code) {
      complete(result.body);
    } else {
      show("응답을 확인할 수 없습니다. 같은 요청 번호로 결과를 확인합니다.");
    }
  } catch (_) {
    show("연결이 끊겼습니다. 새 신청을 만들지 않고 기존 요청의 결과를 확인합니다.");
  } finally {
    busy = false;
    controls();
  }
}
async function start(url, body) {
  if (pending || busy) return;
  save({url, body});
  await send();
}
async function check() {
  if (!pending || busy || document.hidden) return;
  busy = true;
  controls();
  try {
    const result = await request("/trade/api/withdrawals/results/" + encodeURIComponent(pending.body.requestId));
    if (result.status === 200 && result.body.code) complete(result.body);
    else if (result.status === 401 || result.status === 403)
      show("다시 로그인하거나 조회 권한을 확인하세요. 요청 번호는 유지됩니다.");
    // 아직 결과가 없는 404나 서버 오류는 재신청 성공·실패를 의미하지 않습니다.
  } catch (_) { /* 다음 주기에 같은 요청의 결과를 확인합니다. */ }
  finally { busy = false; controls(); }
}
element("withdrawal-form").onsubmit = (event) => {
  event.preventDefault();
  start("/trade/api/withdrawals", {
    requestId: crypto.randomUUID(), asset: element("asset").value.trim(),
    address: element("address").value.trim(), memo: element("memo").value.trim(),
    amount: element("amount").value.trim(),
  });
};
document.querySelectorAll("[data-cancel-withdrawal]").forEach(button => {
  button.onclick = () => start("/trade/api/withdrawals/" + button.dataset.cancelWithdrawal + "/cancel",
      {requestId: crypto.randomUUID()});
});
document.querySelectorAll("[data-transfer-state]").forEach(cell => {
  cell.textContent = stateNames[cell.dataset.transferState] ?? cell.dataset.transferState;
});
element("retry-transfer").onclick = send;
if (pending) show("이전 요청 결과 확인 중: " + pending.body.requestId);
controls();
check();
setInterval(check, 2000);
