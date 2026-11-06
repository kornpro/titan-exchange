"""3 Sentinel의 선출과 주 Redis 종료 후 쓰기 재개. 금융 잔고에는 사용하지 않습니다."""
import time
from lab import Lab, wait

IMAGE = 'public.ecr.aws/docker/library/redis:8.2.3'


def verify():
    with Lab('redis') as lab:
        nodes = []
        for i in range(3):
            args = ['redis-server', '--save', '', '--appendonly', 'yes', '--protected-mode', 'no']
            if nodes:
                args += ['--replicaof', lab.ip(nodes[0]), '6379']
            node = lab.create('redis'+str(i), IMAGE, *args, options=('--memory', '128m'))
            lab.start(node)
            wait(lambda: lab.exec(node, 'redis-cli', 'ping') == 'PONG')
            nodes.append(node)
        original = lab.ip(nodes[0])
        sentinels = []
        for i in range(3):
            config = f'''port 26379
protected-mode no
sentinel monitor titan-cache {original} 6379 2
sentinel down-after-milliseconds titan-cache 1000
sentinel failover-timeout titan-cache 10000
sentinel parallel-syncs titan-cache 1
'''
            node = lab.create('sentinel'+str(i), IMAGE, 'sh', '-c',
                'printf "%s" "$SENTINEL_CONFIG" > /data/sentinel.conf; exec redis-server /data/sentinel.conf --sentinel',
                options=('--memory', '64m', '-e', 'SENTINEL_CONFIG='+config))
            lab.start(node)
            sentinels.append(node)
        sentinel = sentinels[0]
        def master():
            return lab.exec(sentinel, 'redis-cli', '-p', '26379', '--raw',
                            'SENTINEL', 'get-master-addr-by-name', 'titan-cache').splitlines()[0]
        wait(lambda: 'OK' in lab.exec(sentinel, 'redis-cli', '-p', '26379', 'SENTINEL', 'CKQUORUM', 'titan-cache'))
        wait(lambda: 'connected_slaves:2' in lab.exec(nodes[0], 'redis-cli', 'INFO', 'replication'))
        lab.exec(nodes[0], 'redis-cli', 'SET', 'market:price', '100')
        wait(lambda: all(lab.exec(n, 'redis-cli', 'GET', 'market:price') == '100' for n in nodes[1:]))
        started = time.monotonic()
        lab.fence(nodes[0])
        new_ip = wait(lambda: (value if (value := master()) != original else None))
        wait(lambda: lab.exec(sentinel, 'redis-cli', '-h', new_ip, 'SET', 'market:price', '101') == 'OK')
        assert lab.exec(sentinel, 'redis-cli', '-h', new_ip, 'GET', 'market:price') == '101'
        lab.checked('sentinel-promotes-and-client-rediscovers', resume_ms=round((time.monotonic()-started)*1000),
                    sentinels=3, quorum=2, cache_loss_guarantee=False)


if __name__ == '__main__':
    verify()
