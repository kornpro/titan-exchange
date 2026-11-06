"""실제 앱과 복제 인프라를 하나의 내부 네트워크에 연결합니다."""
import ipaddress
import json
import sys
from pathlib import Path
sys.path.append(str(Path(__file__).resolve().parents[1]/'infrastructure'))
from lab import Lab, ROOT, command, wait
import auth

JRE = 'mirror.gcr.io/library/eclipse-temurin:25-jre'
ROUTER = 'titan-ha-router:local'
REDIS = 'public.ecr.aws/docker/library/redis:8.2.3'
KAFKA = 'mirror.gcr.io/apache/kafka:4.1.1'


class Cluster(Lab):
    def __init__(self, keep=False):
        super().__init__('integrated')
        self.directory = ROOT/'dev/runtime'/self.id
        self.directory.mkdir(parents=True)
        self.directory.chmod(0o700)
        self.apps = []
        self.routers = []
        self.primary = None
        self.keep = keep

    def __exit__(self, kind, error, traceback):
        if not error and self.keep:
            manifest = {key: getattr(self, key) for key in
                ('id','names','client','apps','routers','primary','standby','brokers','sentinels','redis_nodes','vip','url')}
            manifest['directory'] = str(self.directory)
            path = self.directory/'cluster.json'
            path.write_text(json.dumps(manifest, indent=2))
            path.chmod(0o600)
            print('실행 중인 구성: '+str(path), flush=True)
            return
        return super().__exit__(kind, error, traceback)

    def options(self, values):
        result = []
        for key, value in values.items():
            result += ['-e', key+'='+str(value)]
        return result

    def sql(self, statement, node=None):
        return self.exec(node or self.primary, 'psql', '-U', 'postgres', '-d', 'titan_test',
                         '-v', 'ON_ERROR_STOP=1', '-Atc', statement)

    def curl(self, url, *arguments):
        return self.exec(self.client, 'curl', '-fsS', '--connect-timeout', '2', '--max-time', '12',
                         *arguments, url, timeout=18)

    def setup(self):
        print('DB와 실행 클라이언트 준비', flush=True)
        self.primary = self.create('db-a','postgres:18.1', options=('--memory','384m',
            '-e','POSTGRES_HOST_AUTH_METHOD=trust','-e','POSTGRES_DB=titan_test'))
        self.start(self.primary)
        wait(lambda: self.sql('SELECT 1') == '1')
        self.client = self.create('client',ROUTER,'infinity',options=('--entrypoint','sleep','--memory','96m'))
        self.start(self.client)
        # 제품 bootJar가 Flyway를 실행합니다. 시험 스키마를 별도로 흉내 내지 않습니다.
        migrator = self.application('migrator', active=False)
        wait(lambda: self.curl('http://migrator:8080/actuator/health/liveness'), seconds=120)
        self.seed()
        self.fence(migrator)
        self.sql('CREATE ROLE replica LOGIN REPLICATION')
        self.exec(self.primary, 'sh','-c','echo "host replication replica all trust" >> "$PGDATA/pg_hba.conf"')
        self.sql('SELECT pg_reload_conf()')
        self.standby = self.replica('db-b', self.primary)
        self.synchronous(self.primary, 'db-b')
        print('Redis Sentinel과 Kafka 클러스터 준비', flush=True)
        self.redis_cluster()
        self.kafka_cluster()
        auth.prepare(self.directory/'auth')
        authority = self.create('auth', ROUTER, '-W','-db','-f','/config/auth.cfg',
            options=('--entrypoint','haproxy','--memory','128m','-v',str(self.directory/'auth')+':/config:ro'))
        self.start(authority)
        wait(lambda: self.exec(authority,'curl','-fsS','--cacert','/config/auth.crt',
                               'https://auth:8443/jwks'))
        print('인증을 켠 제품 앱 두 개 준비', flush=True)
        self.apps = [self.application('app-a'), self.application('app-b')]
        wait(lambda: self.active_app(), seconds=120)
        self.virtual_routers()
        wait(lambda: self.curl(self.url+'/v1/markets'), seconds=60)
        self.checked('integrated-cluster-ready', url=self.url)

    def application(self, short, active=True):
        env = {'DB_URL':'jdbc:postgresql://db-a:5432,db-b:5432/titan_test?targetServerType=primary&hostRecheckSeconds=1',
               'DB_USER':'postgres','DB_PASSWORD':'', 'SERVER_ADDRESS':'0.0.0.0','SERVER_PORT':'8080',
               'TRADING_ENGINE_ENABLED':str(active).lower(), 'TRADING_HA_ENABLED':str(active).lower(),
               'TRADING_HA_POLL_MILLIS':'300','TITAN_TRADING_FEE_ACCOUNT_ID':'00000000-0000-0000-0000-00000000000d'}
        options = ['--memory','512m','-v',str(ROOT/'build/libs/titan-exchange-0.1.0-SNAPSHOT.jar')+':/app.jar:ro']
        java = ['java','-Xms96m','-Xmx256m']
        if active:
            env.update({'SPRING_PROFILES_ACTIVE':'ha-infrastructure','HA_DB_URL':env['DB_URL'],
                'HA_REDIS_SENTINELS':'sentinel0:26379,sentinel1:26379,sentinel2:26379',
                'HA_KAFKA_BOOTSTRAP':'broker1:9092,broker2:9092,broker3:9092',
                'MARKET_REDIS_ENABLED':'true','KAFKA_ENABLED':'true','CUSTOMER_API_ENABLED':'true',
                'JWT_ISSUER':'https://auth:8443','JWT_JWK_SET_URI':'https://auth:8443/jwks','JWT_AUDIENCE':'titan-ha'})
            options += ['-v',str(self.directory/'auth/trust.p12')+':/trust.p12:ro']
            java += ['-Djavax.net.ssl.trustStore=/trust.p12','-Djavax.net.ssl.trustStorePassword=changeit']
        node = self.create(short,JRE,*java,'-jar','/app.jar',options=(*options,*self.options(env)))
        self.start(node)
        return node

    def active_app(self):
        for name in self.apps:
            try:
                self.curl('http://'+self.ip(name)+':8080/actuator/health/readiness')
                return name
            except RuntimeError:
                pass
        return None

    def replica(self, short, source):
        node = self.create(short,'postgres:18.1','bash','-ec',
            'pg_basebackup -h '+self.ip(source)+' -U replica -D /tmp/standby -R -X stream; '
            'exec postgres -D /tmp/standby -c primary_conninfo="host='+self.ip(source)
            +' user=replica application_name='+short.replace('-','_')+'"', options=('--user','postgres','--memory','384m'))
        self.start(node)
        wait(lambda: self.sql('SELECT pg_is_in_recovery()',node)=='t')
        return node

    def synchronous(self, node, replica):
        self.sql("ALTER SYSTEM SET synchronous_standby_names='FIRST 1 ("+replica.replace('-','_')+")'",node)
        self.sql("ALTER SYSTEM SET synchronous_commit='remote_apply'",node)
        self.sql('SELECT pg_reload_conf()',node)
        wait(lambda: self.sql("SELECT count(*) FROM pg_stat_replication WHERE sync_state='sync'",node)=='1')

    def seed(self):
        for table in ('trades','account_trades','ledger_transactions','ledger_entries','transaction_events','admin_audit_logs'):
            self.sql(f'CREATE TABLE exchange.{table}_ha_default PARTITION OF exchange.{table} DEFAULT')
        seed = (ROOT/'dev/seed.sql').read_text()
        seed = seed.replace('OR EXISTS(SELECT 1 FROM assets)', "OR EXISTS(SELECT 1 FROM assets WHERE code<>'RBTC')")
        seed = seed.replace("'titan_demo'","'titan_test'").replace('https://localhost:18444/realms/titan-demo','https://auth:8443')
        self.exec(self.primary,'psql','-U','postgres','-d','titan_test','-v','ON_ERROR_STOP=1',input=seed)
        self.exec(self.primary,'psql','-U','postgres','-d','titan_test','-v','ON_ERROR_STOP=1',
                  input=(ROOT/'dev/opening-ledger.sql').read_text().replace(
                      'https://localhost:18444/realms/titan-demo','https://auth:8443'))

    def redis_cluster(self):
        self.redis_nodes=[]
        for index in range(3):
            args=['redis-server','--save','','--protected-mode','no']
            if index: args+=['--replicaof',self.ip(self.redis_nodes[0]),'6379']
            node=self.create('redis'+str(index),REDIS,*args,options=('--memory','96m'))
            self.start(node)
            self.redis_nodes.append(node)
            wait(lambda: self.exec(node,'redis-cli','ping')=='PONG')
        self.sentinels=[]
        for index in range(3):
            config=f'''port 26379
protected-mode no
sentinel monitor titan-cache {self.ip(self.redis_nodes[0])} 6379 2
sentinel down-after-milliseconds titan-cache 1000
sentinel failover-timeout titan-cache 10000
'''
            node=self.create('sentinel'+str(index),REDIS,'sh','-c',
                'printf "%s" "$TITAN_SENTINEL_CONFIG" > /data/sentinel.conf; exec redis-server /data/sentinel.conf --sentinel',
                options=('--memory','48m','-e','TITAN_SENTINEL_CONFIG='+config))
            self.start(node)
            self.sentinels.append(node)
        wait(lambda: 'OK' in self.exec(self.sentinels[0],'redis-cli','-p','26379','SENTINEL','CKQUORUM','titan-cache'))

    def kafka_cluster(self):
        self.brokers=[]
        for i in range(1,4):
            settings={'KAFKA_NODE_ID':i,'KAFKA_PROCESS_ROLES':'broker,controller',
                'KAFKA_LISTENERS':'PLAINTEXT://:9092,CONTROLLER://:9093',
                'KAFKA_ADVERTISED_LISTENERS':f'PLAINTEXT://broker{i}:9092',
                'KAFKA_LISTENER_SECURITY_PROTOCOL_MAP':'PLAINTEXT:PLAINTEXT,CONTROLLER:PLAINTEXT',
                'KAFKA_INTER_BROKER_LISTENER_NAME':'PLAINTEXT','KAFKA_CONTROLLER_LISTENER_NAMES':'CONTROLLER',
                'KAFKA_CONTROLLER_QUORUM_VOTERS':'1@broker1:9093,2@broker2:9093,3@broker3:9093',
                'CLUSTER_ID':'MkU3OEVBNTcwNTJENDM2Qk','KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR':'3',
                'KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR':'3','KAFKA_TRANSACTION_STATE_LOG_MIN_ISR':'2',
                'KAFKA_MIN_INSYNC_REPLICAS':'2','KAFKA_UNCLEAN_LEADER_ELECTION_ENABLE':'false',
                'KAFKA_AUTO_CREATE_TOPICS_ENABLE':'false','KAFKA_HEAP_OPTS':'-Xms128m -Xmx256m'}
            node=self.create('broker'+str(i),KAFKA,options=('--memory','640m',*self.options(settings)))
            self.start(node)
            self.brokers.append(node)
        wait(lambda: self.kafka('--list')=='',seconds=120)
        self.kafka('--create','--topic','titan.order-results.v1','--partitions','1','--replication-factor','3',
                   '--config','min.insync.replicas=2')

    def kafka(self,*args):
        return self.exec(self.brokers[-1],'/opt/kafka/bin/kafka-topics.sh','--bootstrap-server','localhost:9092',*args,timeout=45)

    def virtual_routers(self):
        subnet=json.loads(command('docker','network','inspect',self.id))[0]['IPAM']['Config'][0]['Subnet']
        network=ipaddress.ip_network(subnet)
        self.vip=str(network.broadcast_address-2)
        router_ips=[]
        self.url='http://'+self.vip+':8080'
        for index in range(2):
            folder=self.directory/('router'+str(index))
            folder.mkdir()
            node=self.create('router'+str(index),ROUTER,'-c',
                'until [ -f /config/ready ]; do sleep 1; done; exec /usr/local/bin/start-ha-router',
                options=('--entrypoint','sh','--memory','128m','--cap-add','NET_ADMIN',
                '-v',str(folder)+':/config:ro'))
            self.routers.append(node)
            self.start(node)
            router_ips.append(self.ip(node))
        for index,node in enumerate(self.routers):
            folder=self.directory/('router'+str(index))
            folder.joinpath('haproxy.cfg').write_text('''global
    nbthread 2
    maxconn 256
    log stdout format raw local0
defaults
    mode http
    timeout connect 2s
    timeout client 15s
    timeout server 15s
    timeout check 2s
    retries 0
frontend api
    bind :8080
    default_backend engines
resolvers docker
    nameserver dns 127.0.0.11:53
    timeout resolve 1s
    timeout retry 1s
    hold valid 2s
backend engines
    option httpchk
    http-check send meth GET uri /actuator/health/readiness
    http-check expect status 200
    default-server inter 500ms fall 2 rise 1 init-state fully-down resolvers docker init-addr libc,none
    server app-a app-a:8080 check
    server app-b app-b:8080 check
''')
            folder.joinpath('keepalived.conf').write_text(f'''global_defs {{
    router_id TITAN_{index}
}}
vrrp_instance API {{
    state BACKUP
    interface eth0
    virtual_router_id 51
    priority {150-index*50}
    advert_int 1
    unicast_src_ip {router_ips[index]}
    unicast_peer {{
        {router_ips[1-index]}
    }}
    virtual_ipaddress {{
        {self.vip}/32 dev eth0
    }}
}}
''')
        # 두 노드의 주소와 설정이 모두 준비된 뒤 VRRP를 시작합니다.
        for index in range(2):
            (self.directory/('router'+str(index))/'ready').touch()
