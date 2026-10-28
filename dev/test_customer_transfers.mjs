import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import vm from 'node:vm';
const elements = new Map();
const stored = new Map();
const calls = [];
let status = 202;
let responseBody = {code:'RESULT_PENDING'};
const context = vm.createContext({URLSearchParams,AbortSignal,JSON,console,setInterval:()=>{},
 document:{hidden:false,body:{dataset:{customer:'buyer'}},
  getElementById(id){if(!elements.has(id))elements.set(id,{}); return elements.get(id);},
  querySelector(){return {content:'csrf'};},querySelectorAll(){return [];}},
 sessionStorage:{getItem:k=>stored.get(k),setItem:(k,v)=>stored.set(k,v),removeItem:k=>stored.delete(k)},
 fetch:async(url,options)=>{calls.push({url,options});return {status,json:async()=>responseBody};}});
vm.runInContext(readFileSync(new URL('../src/main/resources/static/trade/assets/transfers.js',import.meta.url),'utf8'),context);
await vm.runInContext("start('/trade/api/withdrawals',{requestId:'fixed',amount:'0.000000000000000001'})",context);
await vm.runInContext("start('/trade/api/withdrawals',{requestId:'duplicate',amount:'1'})",context);
assert.equal(calls.length,1);
await vm.runInContext('send()',context);
assert.equal(calls[0].options.body,calls[1].options.body);
assert.equal(JSON.parse(calls[1].options.body).amount,'0.000000000000000001');
assert.equal(calls[0].options.headers.csrf,'csrf');
status=404; responseBody={code:'RESULT_NOT_FOUND'};
await vm.runInContext('check()',context);
assert.equal(stored.size,1,'결과 없음은 새 출금 신청을 허용하는 근거가 아닙니다.');
status=200; responseBody={code:'WITHDRAWAL_REQUESTED'};
await vm.runInContext('check()',context);
assert.equal(stored.size,0);
assert.match(elements.get('transfer-status').textContent,/접수/);
console.log('출금 중복 신청 방지·동일 본문 재전송·정밀도·CSRF·결과 미확정 유지: PASS');
