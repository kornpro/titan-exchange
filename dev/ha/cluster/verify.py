#!/usr/bin/env python3
"""실제 제품 앱에 인증 주문을 보내며 같은 접속 주소에서 장애 복구를 확인합니다."""
import json
import time
from decimal import Decimal
from urllib.parse import quote
from topology import Cluster, command, wait
import auth


def order(cluster, request, side='BUY'):
    subject='10000000-0000-0000-0000-00000000000'+('1' if side=='BUY' else '2')
    body={'requestId':request,'market':'TBASE-TQUOTE','side':side,'type':'LIMIT',
          'timeInForce':'GTC','price':'100','quantity':'1'}
    answer=json.loads(cluster.curl(cluster.url+'/v1/orders', '-H','Authorization: Bearer '+auth.token(cluster.directory/'auth',subject),
                                  '-H','Content-Type: application/json','--data',json.dumps(body)))
    if answer.get('code')=='RESULT_PENDING':
        answer=wait(lambda: json.loads(cluster.curl(
            cluster.url+'/v1/commands/by-request-id/'+quote(request,safe=''),
            '-H','Authorization: Bearer '+auth.token(cluster.directory/'auth',subject))), seconds=30)
    if answer.get('code')!='ORDER_ACCEPTED':
        raise RuntimeError('주문 미확정: '+str(answer))
    return answer


def delivered(cluster, count):
    return cluster.sql('SELECT count(*) FROM exchange.kafka_order_receipts')==str(count)


def verify():
    with Cluster() as cluster:
        cluster.setup()
        original=order(cluster,'same-request')
        wait(lambda: delivered(cluster,1),seconds=120)
        cluster.checked('authenticated-order-through-single-vip-and-kafka')

        # 주소는 바꾸지 않습니다. VIP를 가진 프록시를 종료합니다.
        def sole_owner():
            owners=[node for node in cluster.routers
                    if cluster.vip in cluster.exec(node,'ip','-4','addr','show','dev','eth0')]
            return owners[0] if len(owners)==1 else None
        owner=wait(sole_owner)
        time.sleep(3)
        assert sole_owner()==owner
        started=time.monotonic()
        cluster.fence(owner)
        cluster.routers.remove(owner)
        wait(sole_owner)
        wait(lambda: cluster.curl(cluster.url+'/v1/markets'))
        assert order(cluster,'same-request')['commandId']==original['commandId']
        cluster.checked('single-url-router-failover', elapsed_ms=round((time.monotonic()-started)*1000))

        active=cluster.active_app()
        cluster.fence(active)
        cluster.apps.remove(active)
        wait(lambda: cluster.curl(cluster.url+'/actuator/health/readiness'))
        assert order(cluster,'same-request')['commandId']==original['commandId']
        order(cluster,'after-app','SELL')
        wait(lambda: delivered(cluster,2),seconds=120)
        cluster.checked('application-failover-preserves-command-and-settlement')
        replacement_app=cluster.application(active.removeprefix(cluster.id+'-'))
        cluster.apps.append(replacement_app)
        wait(lambda: cluster.curl('http://'+cluster.ip(replacement_app)+':8080/actuator/health/liveness'))
        assert cluster.active_app()!=replacement_app
        cluster.checked('replacement-application-joins-as-standby')

        # 앱 프로세스를 재시작하지 않고 Lettuce가 새 Redis 주소로 연결하는지 확인합니다.
        old_redis=cluster.ip(cluster.redis_nodes[0])
        cluster.fence(cluster.redis_nodes[0])
        sentinel=cluster.sentinels[0]
        def redis_address():
            return cluster.exec(sentinel,'redis-cli','-p','26379','--raw','SENTINEL',
                                'get-master-addr-by-name','titan-cache').splitlines()[0]
        wait(lambda: redis_address()!=old_redis,seconds=90)
        new_redis=redis_address()
        wait(lambda: cluster.exec(sentinel,'redis-cli','-h',new_redis,'ROLE').splitlines()[0]=='master')
        cluster.exec(sentinel,'redis-cli','-h',new_redis,'DEL',
                     'titan:market:v1:{TBASE-TQUOTE}:snapshot')
        def cache_written():
            cluster.curl(cluster.url+'/v1/markets/TBASE-TQUOTE/snapshot')
            return cluster.exec(sentinel,'redis-cli','-h',redis_address(),'EXISTS',
                                'titan:market:v1:{TBASE-TQUOTE}:snapshot')=='1'
        wait(cache_written,seconds=90)
        cluster.checked('running-application-reconnects-to-sentinel-master')

        # 두 브로커 장애 동안 주문은 DB에 남고 Kafka 완료 표시는 찍히지 않습니다.
        command('docker','kill',cluster.brokers[0])
        command('docker','kill',cluster.brokers[1])
        before=int(cluster.sql('SELECT count(*) FROM exchange.kafka_order_receipts'))
        order(cluster,'during-kafka-outage')
        assert cluster.sql("SELECT count(*) FROM exchange.kafka_order_deliveries WHERE delivered_at IS NULL")=='1'
        assert int(cluster.sql('SELECT count(*) FROM exchange.kafka_order_receipts'))==before
        cluster.start(cluster.brokers[0])
        cluster.start(cluster.brokers[1])
        wait(lambda: delivered(cluster,3),seconds=150)
        cluster.checked('application-outbox-drains-after-kafka-quorum-restored')

        # DB 승격에는 옛 주 DB 차단 확인이 선행합니다. 기존 앱과 JDBC 풀은 그대로 둡니다.
        started=time.monotonic()
        command('docker','network','disconnect',cluster.id,cluster.primary)
        cluster.fence(cluster.primary)
        cluster.primary=cluster.standby
        assert cluster.sql('SELECT pg_promote(true,30)')=='t'
        replacement=cluster.replica('db-a',cluster.primary)
        cluster.synchronous(cluster.primary,'db-a')
        wait(lambda: cluster.curl(cluster.url+'/actuator/health/readiness'),seconds=120)
        assert order(cluster,'same-request')['commandId']==original['commandId']
        order(cluster,'after-db','SELL')
        wait(lambda: delivered(cluster,4),seconds=120)
        cluster.checked('running-application-jdbc-reconnects-after-fenced-db-promotion',
                        elapsed_ms=round((time.monotonic()-started)*1000))
        assert cluster.sql('SELECT count(*) FROM exchange.commands')=='5'
        assert cluster.sql('SELECT count(*) FROM exchange.trades')=='2'
        for account,asset,expected in [('b','TQUOTE',999800),('b','TBASE',2),
                                       ('c','TQUOTE',200),('c','TBASE',9998)]:
            balance=cluster.sql("SELECT available||':'||reserved FROM exchange.balances "
                "WHERE account_id='00000000-0000-0000-0000-00000000000"+account+
                "' AND asset_code='"+asset+"'")
            available,reserved=map(Decimal,balance.split(':'))
            assert available==Decimal(expected) and reserved==0, balance
        assert cluster.sql('SELECT count(*) FROM (SELECT ledger_transaction_id,asset_code FROM exchange.ledger_entries GROUP BY 1,2 HAVING sum(amount)<>0) broken')=='0'
        assert cluster.sql('SELECT count(*) FROM exchange.kafka_order_deliveries WHERE delivered_at IS NULL')=='0'
        assert cluster.sql('SELECT count(*) FROM exchange.commands',replacement)=='5'
        cluster.checked('final-financial-and-delivery-reconciliation',commands=5,trades=2,receipts=4)


if __name__=='__main__':
    verify()
