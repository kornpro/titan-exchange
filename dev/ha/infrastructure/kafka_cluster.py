"""3 KRaft 브로커: 복제 3, 최소 ISR 2, acks=all. 부족하면 성공으로 응답하지 않음."""
import time
import re
import os
import shutil
from pathlib import Path
from lab import Lab, wait, command, OUTPUT

IMAGE = 'mirror.gcr.io/apache/kafka:4.1.1'
BIN = '/opt/kafka/bin/'


def verify():
    with Lab('kafka') as lab:
        nodes = []
        for i in range(1, 4):
            settings = {
                'KAFKA_NODE_ID': str(i), 'KAFKA_PROCESS_ROLES': 'broker,controller',
                'KAFKA_LISTENERS': 'PLAINTEXT://:9092,CONTROLLER://:9093',
                'KAFKA_ADVERTISED_LISTENERS': f'PLAINTEXT://broker{i}:9092',
                'KAFKA_LISTENER_SECURITY_PROTOCOL_MAP': 'PLAINTEXT:PLAINTEXT,CONTROLLER:PLAINTEXT',
                'KAFKA_INTER_BROKER_LISTENER_NAME': 'PLAINTEXT',
                'KAFKA_CONTROLLER_LISTENER_NAMES': 'CONTROLLER',
                'KAFKA_CONTROLLER_QUORUM_VOTERS': '1@broker1:9093,2@broker2:9093,3@broker3:9093',
                'CLUSTER_ID': 'MkU3OEVBNTcwNTJENDM2Qk',
                'KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR': '3',
                'KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR': '3',
                'KAFKA_TRANSACTION_STATE_LOG_MIN_ISR': '2',
                'KAFKA_DEFAULT_REPLICATION_FACTOR': '3', 'KAFKA_MIN_INSYNC_REPLICAS': '2',
                'KAFKA_UNCLEAN_LEADER_ELECTION_ENABLE': 'false',
                'KAFKA_AUTO_CREATE_TOPICS_ENABLE': 'false',
                'KAFKA_HEAP_OPTS': '-Xms256m -Xmx384m',
                'KAFKA_LOG_DIRS': '/var/lib/kafka/data',
            }
            options = ['--memory', '768m']
            for key, value in settings.items():
                options += ['-e', key+'='+value]
            node = lab.create('broker'+str(i), IMAGE, options=options)
            lab.start(node)
            nodes.append(node)
        client = nodes[2]
        def cli(tool, *args, input=None):
            return lab.exec(client, BIN+tool+'.sh', '--bootstrap-server', 'localhost:9092',
                            *args, input=input, timeout=45)
        wait(lambda: cli('kafka-topics', '--list') == '', seconds=120)
        cli('kafka-topics', '--create', '--topic', 'ha-results', '--replica-assignment', '1:2:3',
            '--config', 'min.insync.replicas=2', '--config', 'unclean.leader.election.enable=false')
        OUTPUT.mkdir(parents=True, exist_ok=True)
        jar = OUTPUT / 'kafka-clients.jar'
        command('docker', 'cp', client+':/opt/kafka/libs/kafka-clients-4.1.1.jar', str(jar))
        javac = str(Path(os.environ['JAVA_HOME'])/'bin/javac') if os.environ.get('JAVA_HOME') else shutil.which('javac')
        command(javac, '--release', '17', '-cp', str(jar), '-d', str(OUTPUT),
                str(Path(__file__).with_name('KafkaProbe.java')))
        for node in nodes:
            command('docker', 'cp', str(OUTPUT/'KafkaProbe.class'), node+':/tmp/KafkaProbe.class')
        def probe(action, value):
            return lab.exec(client, 'java', '-cp', '/opt/kafka/libs/*:/tmp', 'KafkaProbe', action, value, timeout=35)
        def produce(value):
            return probe('write', value)
        assert 'ACKNOWLEDGED=before' in produce('before')
        started = time.monotonic()
        lab.fence(nodes[0])
        wait(lambda: 'ACKNOWLEDGED=after' in produce('after'), seconds=60)
        # 재시도는 중복 가능하므로 이벤트 소비자는 업무 ID로 중복을 제거해야 합니다.
        received = probe('read', '2')
        assert 'before' in received and 'after' in received
        lab.checked('one-broker-loss-keeps-acknowledged-events', resume_ms=round((time.monotonic()-started)*1000))
        description = cli('kafka-topics', '--describe', '--topic', 'ha-results')
        leader = int(re.search(r'Leader: (\d+)', description).group(1))
        assert leader in (2, 3), description
        client = nodes[leader-1]
        stopped = nodes[2 if leader == 2 else 1]
        command('docker', 'kill', stopped)
        try:
            result = produce('must-not-acknowledge')
        except RuntimeError as error:
            result = str(error)
        assert 'NOT_ACKNOWLEDGED=' in result, result
        lab.checked('below-minimum-replicas-rejects-publication', replication=3, min_isr=2, acks='all')
        lab.start(stopped)
        wait(lambda: 'ACKNOWLEDGED=recovered' in produce('recovered'), seconds=90)
        lab.checked('publication-resumes-after-quorum-returns')


if __name__ == '__main__':
    verify()
