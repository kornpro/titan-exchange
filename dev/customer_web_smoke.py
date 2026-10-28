"""로컬 합성 계정으로 고객 로그인 → 주문 → 부분 체결 → 취소를 확인합니다.
실제 자금이 없는 titan-demo 환경 전용입니다. 토큰·쿠키는 출력하지 않습니다.
"""
import http.cookiejar
import json
from pathlib import Path
import ssl
import urllib.error
import urllib.parse
import urllib.request
import uuid
from html.parser import HTMLParser

ROOT=Path(__file__).resolve().parents[1]
RUNTIME=ROOT/'dev/runtime'
BASE='https://localhost:18443'

class Form(HTMLParser):
    def __init__(self, html):
        super().__init__();self.action=None;self.meta={};self.feed(html)
    def handle_starttag(self, tag, attributes):
        attrs=dict(attributes)
        if tag=='form' and attrs.get('id')=='kc-form-login':self.action=attrs.get('action')
        if tag=='meta':self.meta[attrs.get('name')]=attrs.get('content')

class Customer:
    def __init__(self):
        context=ssl.create_default_context(cafile=str(RUNTIME/'certs/localhost.crt'))
        self.http=urllib.request.build_opener(urllib.request.HTTPSHandler(context=context),
            urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
        self.csrf=None
    def request(self,path,body=None,csrf=True,form=False):
        headers={}
        if body is not None:
            headers['Content-Type']='application/x-www-form-urlencoded' if form else 'application/json'
            if csrf and self.csrf:headers['X-CSRF-TOKEN']=self.csrf
        data=None if body is None else (urllib.parse.urlencode(body) if form else json.dumps(body)).encode()
        req=urllib.request.Request(path if path.startswith('https://') else BASE+path,data=data,headers=headers)
        try:
            with self.http.open(req,timeout=15) as response:return response.status,response.read().decode()
        except urllib.error.HTTPError as error:return error.code,error.read().decode()
    def login(self,name,password):
        status,html=self.request('/oauth2/authorization/customer')
        page=Form(html)
        assert status==200 and page.action,'login form unavailable'
        assert page.action.startswith('https://localhost:18444/realms/titan-demo/'),'unexpected login destination'
        status,html=self.request(page.action,{'username':name,'password':password},form=True)
        assert status==200 and 'data-authenticated="true"' in html,'customer login failed'
        self.csrf=Form(html).meta['csrf-token']
    def json(self,path,body=None,csrf=True):
        status,text=self.request(path,body,csrf)
        try:return status,json.loads(text)
        except ValueError:return status,{}

def main():
    access=json.loads((RUNTIME/'access.json').read_text())
    guest=Customer();assert guest.json('/trade/api/balances')[0]==401
    assert guest.json('/v1/markets/TBASE-TQUOTE/snapshot')[0]==200
    buyer=Customer();buyer.login('buyer',access['buyer'])
    seller=Customer();seller.login('seller',access['seller'])
    assert buyer.json('/trade/api/balances')[0]==200
    def order(customer,side,quantity):
        body={'requestId':str(uuid.uuid4()),'market':'TBASE-TQUOTE','side':side,
              'type':'LIMIT','timeInForce':'GTC','price':'100','quantity':quantity}
        assert customer.json('/trade/api/orders',body,csrf=False)[0]==403
        status,result=customer.json('/trade/api/orders',body)
        assert status==200 and result.get('orderId'),f'order failed: {status} {result.get("code")}'
        return result
    buy=order(buyer,'BUY','1')
    sell=order(seller,'SELL','0.4')
    status,tape=guest.json('/v1/markets/TBASE-TQUOTE/snapshot')
    assert status==200 and any(t['price'].startswith('100') for t in tape['trades'])
    status,canceled=buyer.json('/trade/api/orders/'+buy['orderId']+'/cancel',{'requestId':str(uuid.uuid4())})
    assert status==200 and canceled['code']=='ORDER_CANCELED'
    import datetime
    now=datetime.datetime.now(datetime.timezone.utc)
    query=urllib.parse.urlencode({'from':(now-datetime.timedelta(days=30)).isoformat(),
        'to':(now+datetime.timedelta(seconds=1)).isoformat(),'market':'TBASE-TQUOTE'})
    status,orders=buyer.json('/trade/api/orders?'+query)
    assert status==200 and any(o['orderId']==buy['orderId'] and o['status']=='CANCELED' for o in orders['items'])
    assert all(o['orderId']!=sell['orderId'] for o in orders['items'])
    report={'status':'PASS','scope':'LOCAL_SYNTHETIC_CUSTOMER_WEB','buyOrderId':buy['orderId'],
        'sellOrderId':sell['orderId'],'checks':['OIDC login','anonymous denied','CSRF rejection',
        'balance','limit order','public trade snapshot','cancel','own order history']}
    (RUNTIME/'customer-web-smoke.json').write_text(json.dumps(report,indent=2)+'\n')
    print('고객 로그인·CSRF·주문·체결·취소·본인 조회: PASS')

if __name__=='__main__':main()
