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
