"use strict";
const nodeButton = document.getElementById("node-status");
const addressButton = document.getElementById("issue-address");
const statusText = document.getElementById("bitcoin-status");
let busy = false;
async function loadBitcoin(address) {
  if (busy) return;
  busy = true;
  nodeButton.disabled = addressButton.disabled = true;
  statusText.textContent = address ? "내 주소를 확인하고 있습니다…" : "노드 연결 확인 중…";
  try {
    const headers = {};
    if (address) headers[document.querySelector('meta[name="csrf-header"]').content] =
      document.querySelector('meta[name="csrf-token"]').content;
    const response = await fetch("/trade/api/bitcoin/" + (address ? "address" : "status"), {
      method: address ? "POST" : "GET", headers, cache: "no-store", signal: AbortSignal.timeout(30000),
    });
    if (!response.ok) {
      statusText.textContent = response.status === 401 || response.status === 403
        ? "다시 로그인하거나 입금 주소 발급 권한을 확인하세요."
        : "노드·지갑·네트워크 설정을 확인하세요. 다시 요청해도 같은 계정의 주소를 조회합니다.";
      return;
    }
    const body = await response.json();
    if (address) {
      document.getElementById("bitcoin-address").value = body.address;
      statusText.textContent = "RBTC / BITCOIN_REGTEST · 내 주소 확인 완료";
    } else {
      statusText.textContent = body.chain + " 연결 완료 · 블록 높이 " + body.blocks;
    }
  } catch (_) {
    statusText.textContent = "응답을 확인하지 못했습니다. 잠시 후 같은 버튼으로 재확인하세요.";
  } finally {
    busy = false;
    nodeButton.disabled = addressButton.disabled = false;
  }
}
nodeButton.onclick = () => loadBitcoin(false);
addressButton.onclick = () => loadBitcoin(true);
