"use strict";
const $ = (id) => document.getElementById(id);
const authenticated = document.body.dataset.authenticated === "true";
const storageKey = "titan-command:" + document.body.dataset.customer;
let pending = null;
try {
  pending = JSON.parse(sessionStorage.getItem(storageKey));
} catch (_) {
  /* 저장 불가 시 메모리에서 유지 */
}
let market = "";
let marketOpen = false;
let snapshotBusy = false;
let accountBusy = false;
let commandBusy = false;
let orderCursor = null;
let balanceCursor = null;
let tradeCursor = null;
let tradeRange;
let historyRange;
let generation = 0;

async function request(url, options = {}) {
  const headers = { "Content-Type": "application/json", ...options.headers };
  if (options.method === "POST")
    headers[document.querySelector('meta[name="csrf-header"]').content] =
      document.querySelector('meta[name="csrf-token"]').content;
  const response = await fetch(url, {
    ...options,
    headers,
    cache: "no-store",
    signal: AbortSignal.timeout(10000),
  });
  const body = await response.json().catch(() => ({}));
  return { status: response.status, body };
}
// Number로 변환하지 않고 표시용 끝자리 0만 제거합니다.
function amount(value) {
  return String(value).replace(/(\.\d*?[1-9])0+$|\.0+$/, "$1");
}
function text(id, value) {
  $(id).textContent = value;
}
function row(target, values) {
  const tr = document.createElement("tr");
  for (const value of values) {
    const td = document.createElement("td");
    td.textContent = value;
    tr.append(td);
  }
  $(target).append(tr);
  return tr;
}
function empty(target, columns, message) {
  const tr = row(target, [message]);
  tr.firstChild.colSpan = columns;
  tr.firstChild.className = "empty";
}
function time(value) {
  return new Date(value).toLocaleTimeString("ko-KR", { hour12: false });
}
function savePending(value) {
  pending = value;
  try {
    if (value) sessionStorage.setItem(storageKey, JSON.stringify(value));
    else sessionStorage.removeItem(storageKey);
  } catch (_) {}
  controls();
}
function controls() {
  $("submit-order").disabled =
    !authenticated || !marketOpen || !!pending || commandBusy;
  text(
    "submit-order",
    !authenticated
      ? "로그인 후 주문"
      : !marketOpen
        ? "주문 불가 시장"
        : "지정가 주문하기",
  );
  $("pending-actions").hidden = !pending;
  $("retry-command").disabled = commandBusy;
  document
    .querySelectorAll("[data-cancel]")
    .forEach((button) => (button.disabled = !!pending || commandBusy));
}
async function refreshMarket() {
  if (!market || snapshotBusy || document.hidden) return;
  snapshotBusy = true;
  const selected = market;
  try {
    const result = await request(
      "/v1/markets/" + encodeURIComponent(selected) + "/snapshot",
    );
    if (selected !== market) return;
    if (result.status !== 200) throw new Error("시세 조회 실패");
    const data = result.body;
    marketOpen = data.market.status === "OPEN";
    for (const [target, levels] of [
      ["asks", data.asks],
      ["bids", data.bids],
    ]) {
      $(target).replaceChildren();
      levels.forEach((level) => row(target, [amount(level.price), amount(level.quantity)]));
      if (!levels.length) empty(target, 2, "대기 주문 없음");
    }
    $("tape").replaceChildren();
    data.trades.forEach((t) =>
      row("tape", [time(t.recordedAt), amount(t.price), amount(t.quantity)]),
    );
    if (!data.trades.length) empty("tape", 3, "최근 24시간 체결 없음");
    text("last-price", amount(data.trades[0]?.price ?? "—"));
    text(
      "market-status",
      data.market.status === "OPEN" ? "거래 중" : data.market.status,
    );
    text("quote-unit", data.market.quoteAsset);
    text("base-unit", data.market.baseAsset);
    text("feed-status", "● " + time(data.observedAt) + " 갱신 · 2초 간격");
    $("feed-status").className = "";
  } catch (_) {
    marketOpen = false;
    text("feed-status", "시세 연결 지연 · 마지막 표시값입니다");
    $("feed-status").className = "failed";
  } finally {
    snapshotBusy = false;
    controls();
  }
}
const statusNames = {
  OPEN: "미체결",
  PARTIALLY_FILLED: "부분 체결",
  FILLED: "체결 완료",
  CANCELED: "취소 완료",
};
async function loadOrders(append = false) {
  const current = generation;
  if (!append) {
    historyRange = {
      from: new Date(Date.now() - 30 * 86400000).toISOString(),
      to: new Date().toISOString(),
    };
    orderCursor = null;
  }
  const query = new URLSearchParams({ ...historyRange, market });
  if (append && orderCursor) query.set("cursor", orderCursor);
  const result = await request("/trade/api/orders?" + query);
  if (current !== generation) return;
  if (result.status !== 200)
    throw new Error(
      result.status === 401
        ? "로그인이 만료됐습니다. 다시 로그인해 주세요."
        : "주문 조회 권한·연결을 확인해 주세요.",
    );
  if (!append) $("orders").replaceChildren();
  for (const order of result.body.items) {
    const tr = row("orders", [
      new Date(order.createdAt).toLocaleString("ko-KR"),
      order.side === "BUY" ? "매수" : "매도",
      amount(order.price),
      amount(order.originalQuantity),
      amount(order.filledQuantity),
      amount(order.remainingQuantity),
      statusNames[order.status] ?? order.status,
      "",
    ]);
    if (["OPEN", "PARTIALLY_FILLED"].includes(order.status)) {
      const button = document.createElement("button");
      button.textContent = "취소";
      button.dataset.cancel = order.orderId;
      button.onclick = () =>
        startCommand("/trade/api/orders/" + order.orderId + "/cancel", {
          requestId: crypto.randomUUID(),
        });
      tr.lastChild.append(button);
    }
  }
  if (!$("orders").children.length)
    empty("orders", 8, "선택 기간의 주문이 없습니다");
  orderCursor = result.body.nextCursor;
  $("more-orders").hidden = !result.body.hasNext;
  controls();
}
async function loadTrades(append = false) {
  const current = generation;
  if (!append) {
    // 더 보기에서도 같은 기간을 유지해야 커서의 조회 조건이 바뀌지 않습니다.
    tradeRange = {
      from: new Date(Date.now() - 30 * 86400000).toISOString(),
      to: new Date().toISOString(),
    };
    tradeCursor = null;
    $("more-trades").hidden = true;
  }
  const query = new URLSearchParams({ ...tradeRange, market });
  if (append && tradeCursor) query.set("cursor", tradeCursor);
  const result = await request("/trade/api/trades?" + query);
  if (current !== generation) return;
  if (result.status !== 200)
    throw new Error(result.status === 401
      ? "로그인이 만료됐습니다. 다시 로그인해 주세요."
      : "체결 조회 권한·연결을 확인해 주세요.");
  if (!append) $("my-trades").replaceChildren();
  for (const trade of result.body.items) {
    row("my-trades", [
      new Date(trade.recordedAt).toLocaleString("ko-KR"),
      trade.market,
      trade.side === "BUY" ? "매수" : "매도",
      amount(trade.price),
      amount(trade.quantity),
      amount(trade.quoteAmount),
      amount(trade.fee),
      trade.orderId,
    ]);
  }
  if (!$("my-trades").children.length)
    empty("my-trades", 8, "선택 기간의 체결이 없습니다");
  tradeCursor = result.body.nextCursor;
  $("more-trades").hidden = !result.body.hasNext;
}
async function loadBalances(append = false) {
  const result = await request(
    "/trade/api/balances" +
      (append && balanceCursor
        ? "?cursor=" + encodeURIComponent(balanceCursor)
        : ""),
  );
  if (result.status !== 200)
    throw new Error(
      result.status === 401
        ? "로그인이 만료됐습니다. 다시 로그인해 주세요."
        : "잔고 조회 권한·연결을 확인해 주세요.",
    );
  if (!append) $("balances").replaceChildren();
  result.body.items.forEach((b) =>
    row("balances", [b.asset, amount(b.available), amount(b.reserved), amount(b.total)]),
  );
  if (!$("balances").children.length) empty("balances", 4, "잔고 없음");
  balanceCursor = result.body.nextCursor;
  $("more-balances").hidden = !result.body.hasNext;
}
async function refreshAccount() {
  if (!authenticated || !market || accountBusy) return;
  accountBusy = true;
  const selected = market;
  try {
    const results = await Promise.allSettled([loadOrders(), loadBalances(), loadTrades()]);
    if (selected !== market) return;
    const failure = results.find((result) => result.status === "rejected");
    if (failure) throw failure.reason;
    text(
      "account-status",
      "내 계정 조회 완료 · " + new Date().toLocaleTimeString("ko-KR"),
    );
  } catch (error) {
    text("account-status", error.message);
  } finally {
    accountBusy = false;
    if (selected !== market) refreshAccount();
  }
}
const resultMessages = {
  ORDER_ACCEPTED: "주문이 접수됐습니다",
  ORDER_CANCELED: "남은 주문을 취소했습니다",
  ORDER_ALREADY_CLOSED: "이미 체결 또는 취소된 주문입니다",
  ORDER_NOT_FOUND: "취소할 주문을 찾을 수 없습니다",
  INSUFFICIENT_BALANCE: "주문 가능한 잔고가 부족합니다",
  MARKET_PAUSED: "거래가 중지된 시장입니다",
  INVALID_ORDER: "가격·수량과 시장의 주문 단위를 확인해 주세요",
  ACCOUNT_TRADING_BLOCKED: "계정의 거래가 제한돼 있습니다",
};
async function complete(result) {
  const message = resultMessages[result.code] ?? "요청 결과: " + result.code;
  text("command-status", message + " · 확인 번호 " + pending.body.requestId);
  savePending(null);
  await Promise.all([refreshMarket(), refreshAccount()]);
}
async function sendPending() {
  if (!pending || commandBusy) return;
  commandBusy = true;
  controls();
  try {
    const result = await request(pending.url, {
      method: "POST",
      body: JSON.stringify(pending.body),
    });
    if (result.status === 202 || result.status >= 500)
      text("command-status", "결과 확인 중 · 요청 " + pending.body.requestId);
    else if (result.status === 401 || result.status === 403)
      text(
        "command-status",
        "로그인 또는 권한을 확인해 주세요. 요청 번호는 유지됩니다.",
      );
    else if (result.body.code) await complete(result.body);
    else if (result.status === 400) {
      text(
        "command-status",
        result.body.detail ?? "입력 형식을 확인해 주세요.",
      );
      savePending(null);
    } else
      text(
        "command-status",
        "응답을 확인할 수 없습니다. 요청 번호를 유지합니다.",
      );
  } catch (_) {
    text(
      "command-status",
      "응답 연결이 끊겼습니다. 같은 요청의 결과를 확인합니다.",
    );
  } finally {
    commandBusy = false;
    controls();
  }
}
async function startCommand(url, body) {
  if (pending || commandBusy || !authenticated) return;
  savePending({ url, body });
  await sendPending();
}
async function checkPending() {
  if (!pending || commandBusy || !authenticated || document.hidden) return;
  commandBusy = true;
  try {
    const result = await request(
      "/trade/api/results/" + encodeURIComponent(pending.body.requestId),
    );
    if (result.status === 200 && result.body.code) await complete(result.body);
    else if (result.status === 401 || result.status === 403)
      text("command-status", "로그인 또는 권한을 확인해 주세요. 처리 중 요청 번호는 유지됩니다.");
  } catch (_) {
    /* 다음 주기에 동일 요청을 조회합니다. 주문을 자동으로 새로 만들지 않습니다. */
  } finally {
    commandBusy = false;
    controls();
  }
}
$("order-form").onsubmit = (event) => {
  event.preventDefault();
  if (!marketOpen) return;
  startCommand("/trade/api/orders", {
    requestId: crypto.randomUUID(),
    market,
    side: $("side").value,
    type: "LIMIT",
    timeInForce: "GTC",
    price: $("price").value.trim(),
    quantity: $("quantity").value.trim(),
  });
};
$("market").onchange = async () => {
  market = $("market").value;
  generation++;
  $("orders").replaceChildren();
  $("more-orders").hidden = true;
  $("my-trades").replaceChildren();
  $("more-trades").hidden = true;
  tradeCursor = null;
  marketOpen = false;
  controls();
  await refreshMarket();
  await refreshAccount();
};
$("refresh-account").onclick = refreshAccount;
$("retry-command").onclick = sendPending;
$("more-orders").onclick = async () => {
  if (accountBusy) return;
  accountBusy = true;
  try {
    await loadOrders(true);
  } catch (e) {
    text("account-status", e.message);
  } finally {
    accountBusy = false;
  }
};
$("more-trades").onclick = async () => {
  if (accountBusy || !tradeCursor) return;
  accountBusy = true;
  const selected = market;
  $("more-trades").disabled = true;
  try {
    await loadTrades(true);
  } catch (error) {
    if (selected === market) text("account-status", error.message);
  } finally {
    accountBusy = false;
    $("more-trades").disabled = false;
    if (selected !== market) refreshAccount();
  }
};
$("more-balances").onclick = async () => {
  if (accountBusy) return;
  accountBusy = true;
  try {
    await loadBalances(true);
  } catch (e) {
    text("account-status", e.message);
  } finally {
    accountBusy = false;
  }
};
async function start() {
  try {
    let cursor = null;
    do {
      const response = await request(
        "/v1/markets?size=50" +
          (cursor ? "&cursor=" + encodeURIComponent(cursor) : ""),
      );
      if (response.status !== 200) throw new Error();
      for (const item of response.body.items) {
        const option = document.createElement("option");
        option.value = item.symbol;
        option.textContent = item.symbol;
        $("market").append(option);
      }
      cursor = response.body.nextCursor;
    } while (cursor);
    market = $("market").value;
    if (!market) {
      text("feed-status", "등록된 시장이 없습니다");
      return;
    }
    await refreshMarket();
    await refreshAccount();
    if (authenticated)
      text(
        "command-status",
        pending
          ? "이전 요청 결과 확인 중 · " + pending.body.requestId
          : "가격과 수량을 입력하세요.",
      );
    await checkPending();
  } catch (_) {
    text("feed-status", "시장 목록을 불러오지 못했습니다. 새로고침해 주세요.");
  }
}
controls();
start();
setInterval(refreshMarket, 2000);
setInterval(checkPending, 2000);
