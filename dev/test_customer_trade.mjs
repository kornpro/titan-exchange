// 브라우저의 네트워크 응답만 바꿔 요청 번호 보존과 중복 클릭 방지를 확인합니다.
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import vm from 'node:vm';
const elements=new Map();
const element=()=>({textContent:'',content:'X-CSRF-TOKEN',dataset:{},children:[],value:'',
  append(node){this.children.push(node);this.firstChild=this.children[0];this.lastChild=node;},
  replaceChildren(){this.children=[];}});
const stored=new Map();
let calls=[];
let status=202;
const context=vm.createContext({console,URLSearchParams,Date,JSON,AbortSignal,setInterval:()=>{},
  document:{hidden:false,body:{dataset:{authenticated:'true',customer:'test'}},
    getElementById(id){if(!elements.has(id))elements.set(id,element());return elements.get(id);},
    querySelector:()=>element(),querySelectorAll:()=>[],createElement:element},
  sessionStorage:{getItem:key=>stored.get(key),setItem:(key,value)=>stored.set(key,value),removeItem:key=>stored.delete(key)},
  fetch:async(url,options)=>{
    if(url.startsWith('/v1/markets?'))return {status:200,json:async()=>({items:[],nextCursor:null})};
    calls.push({url,body:options.body});
    return {status,json:async()=>status===202?{code:'RESULT_PENDING'}:{code:'ORDER_PLACED'}};
  }});
vm.runInContext(readFileSync(new URL('../src/main/resources/static/trade/assets/trade.js',import.meta.url),'utf8'),context);
await new Promise(resolve=>setImmediate(resolve));
await vm.runInContext("startCommand('/trade/api/orders',{requestId:'same-id',price:'0.000000000000000001',quantity:'1'})",context);
await vm.runInContext("startCommand('/trade/api/orders',{requestId:'different-id'})",context);
assert.equal(calls.length,1,'처리 대기 중 새 주문을 보내면 안 됩니다.');
await vm.runInContext('sendPending()',context);
assert.equal(calls[0].body,calls[1].body,'재전송은 원래 본문과 요청 번호를 보존해야 합니다.');
assert.equal(JSON.parse(calls[0].body).price,'0.000000000000000001');
status=200;
await vm.runInContext('checkPending()',context);
assert.equal(stored.size,0,'완료된 요청은 대기 목록에서 제거해야 합니다.');
assert.equal(vm.runInContext("amount('100.000000000000000000')",context),'100');
assert.equal(vm.runInContext("amount('0.000000000000000001')",context),'0.000000000000000001');
console.log('주문 대기·중복 클릭·동일 요청 재전송·문자열 금액 표시: PASS');

// 체결 페이징은 기간·시장·정밀도를 유지하고 이전 시장의 늦은 응답을 버립니다.
const trade = {recordedAt:'2026-10-28T00:00:00Z', market:'BTC-KRW', side:'BUY',
  price:'100.0000', quantity:'0.000000000000000001', quoteAmount:'0.000000000000000100',
  fee:'0.000000000000000001', orderId:'my-order'};
const tradeUrls=[];
context.fetch=async(url)=>{
  tradeUrls.push(url);
  return {status:200,json:async()=>({items:[trade],hasNext:tradeUrls.length===1,nextCursor:tradeUrls.length===1?'next-page':null})};
};
vm.runInContext("market='BTC-KRW'",context);
await vm.runInContext('loadTrades()',context);
await vm.runInContext('loadTrades(true)',context);
const firstQuery=new URL(tradeUrls[0],'https://localhost').searchParams;
const secondQuery=new URL(tradeUrls[1],'https://localhost').searchParams;
assert.equal(firstQuery.get('from'),secondQuery.get('from'));
assert.equal(firstQuery.get('to'),secondQuery.get('to'));
assert.equal(secondQuery.get('cursor'),'next-page');
assert.equal(secondQuery.get('market'),'BTC-KRW');
assert.equal(elements.get('my-trades').children.length,2);
assert.equal(elements.get('my-trades').children[0].children[4].textContent,trade.quantity);
assert.equal(elements.get('my-trades').children[0].children[6].textContent,trade.fee);
assert.equal(elements.get('more-trades').hidden,true);
let release;
context.fetch=()=>new Promise(resolve=>{release=resolve;});
const delayed=vm.runInContext('loadTrades()',context);
vm.runInContext("generation++; market='ETH-KRW'; $('my-trades').replaceChildren()",context);
release({status:200,json:async()=>({items:[trade],hasNext:false,nextCursor:null})});
await delayed;
assert.equal(elements.get('my-trades').children.length,0,'이전 시장의 체결을 새 시장에 표시하면 안 됩니다.');
context.fetch=async()=>({status:200,json:async()=>({items:[],hasNext:false,nextCursor:null})});
await vm.runInContext('loadTrades()',context);
assert.equal(elements.get('my-trades').children[0].firstChild.textContent,'선택 기간의 체결이 없습니다');
console.log('본인 체결 표시·커서 기간 유지·소수 정밀도·시장 변경 응답 격리·빈 내역: PASS');
