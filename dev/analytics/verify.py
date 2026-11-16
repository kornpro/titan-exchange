#!/usr/bin/env python3
"""이번 실행 전용 Kafka·DB에서 결과 전달을 확인하고 만든 컨테이너만 삭제합니다."""
import os
from pathlib import Path
import socket
import subprocess
import time
import uuid
import json
import urllib.request
import signal

ROOT = Path(__file__).resolve().parents[2]


def run(*args):
    result = subprocess.run(args, cwd=ROOT, text=True, stdout=subprocess.PIPE,
                            stderr=subprocess.STDOUT, timeout=90)
    if result.returncode:
        raise RuntimeError(result.stdout.strip())
    return result.stdout.strip()


def main():
    token = uuid.uuid4().hex[:12]
    names = []
    processes = []
    env = os.environ.copy()
    output = ROOT / "dev/runtime/analytics-verification"
    output.mkdir(parents=True, exist_ok=True)
    try:
        db = f"titan-kafka-db-{token}"
        run("docker", "create", "--name", db, "--memory", "512m", "--cpus", "2",
            "-p", "127.0.0.1::5432", "-e", "POSTGRES_USER=titan", "-e", "POSTGRES_DB=titan_test",
            "-e", "POSTGRES_PASSWORD=isolated-test-only", "postgres:18.1")
        names.append(db)
        run("docker", "start", db)
        port = run("docker", "port", db, "5432/tcp").rsplit(":", 1)[1]
        env.update(TEST_DB_URL=f"jdbc:postgresql://127.0.0.1:{port}/titan_test",
                   TEST_DB_USER="titan", TEST_DB_PASSWORD="isolated-test-only")
        broker = f"titan-kafka-broker-{token}"
        with socket.socket() as reservation:
            reservation.bind(("127.0.0.1", 0))
            kafka_port = reservation.getsockname()[1]
        settings = {
            "KAFKA_NODE_ID": "1", "KAFKA_PROCESS_ROLES": "broker,controller",
            "KAFKA_LISTENERS": "EXTERNAL://:9092,INTERNAL://:19093,CONTROLLER://:9093",
            "KAFKA_ADVERTISED_LISTENERS": f"EXTERNAL://127.0.0.1:{kafka_port},INTERNAL://localhost:19093",
            "KAFKA_LISTENER_SECURITY_PROTOCOL_MAP": "EXTERNAL:PLAINTEXT,INTERNAL:PLAINTEXT,CONTROLLER:PLAINTEXT",
            "KAFKA_INTER_BROKER_LISTENER_NAME": "INTERNAL", "KAFKA_CONTROLLER_LISTENER_NAMES": "CONTROLLER",
            "KAFKA_CONTROLLER_QUORUM_VOTERS": "1@localhost:9093", "CLUSTER_ID": "MkU3OEVBNTcwNTJENDM2Qk",
            "KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR": "1", "KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR": "1",
            "KAFKA_TRANSACTION_STATE_LOG_MIN_ISR": "1", "KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS": "0",
            "KAFKA_AUTO_CREATE_TOPICS_ENABLE": "false", "KAFKA_LOG_DIRS": "/var/lib/kafka/data",
            "KAFKA_HEAP_OPTS": "-Xms256m -Xmx512m",
        }
        arguments = []
        for key, value in settings.items():
            arguments += ["-e", f"{key}={value}"]
        run("docker", "create", "--name", broker, "--memory", "1g", "--cpus", "2",
            "-p", f"127.0.0.1:{kafka_port}:9092", *arguments, "mirror.gcr.io/apache/kafka:4.1.1")
        names.append(broker)
        run("docker", "start", broker)
        env["TEST_KAFKA_BOOTSTRAP"] = f"127.0.0.1:{kafka_port}"
        for _ in range(30):
            try:
                run("docker", "exec", broker, "/opt/kafka/bin/kafka-topics.sh", "--bootstrap-server", "localhost:19093", "--list")
                break
            except RuntimeError:
                time.sleep(1)
        else:
            raise RuntimeError("Kafka 시작 실패: " + run("docker", "logs", "--tail", "30", broker))
        prefix="analytics-test-"+token
        env.update(ANALYTICS_KAFKA=f"127.0.0.1:{kafka_port}",ANALYTICS_PREFIX=prefix,
                   ANALYTICS_PASSWORD=uuid.uuid4().hex,
                   ANALYTICS_STATE=str(output/token/"state"))
        for suffix in ("events","metrics","rejected"):
            run("docker","exec",broker,"/opt/kafka/bin/kafka-topics.sh","--bootstrap-server","localhost:19093",
                "--create","--topic",prefix+"."+suffix,"--partitions","3","--replication-factor","1")
        clickhouse="titan-analytics-store-"+token
        with socket.socket() as reservation:
            reservation.bind(("127.0.0.1",0))
            clickhouse_port=reservation.getsockname()[1]
        run("docker","create","--name",clickhouse,"--memory","2g","--cpus","2",
            "-p",f"127.0.0.1:{clickhouse_port}:8123","-e","CLICKHOUSE_USER=analytics",
            "-e","CLICKHOUSE_PASSWORD="+env["ANALYTICS_PASSWORD"],
            "-e","CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT=1",
            "mirror.gcr.io/clickhouse/clickhouse-server:25.8")
        names.append(clickhouse);run("docker","start",clickhouse)
        port=run("docker","port",clickhouse,"8123/tcp").rsplit(":",1)[1]
        env["ANALYTICS_CLICKHOUSE"]="http://127.0.0.1:"+port
        for _ in range(60):
            try:
                urllib.request.urlopen(env["ANALYTICS_CLICKHOUSE"]+"/ping",timeout=2).read();break
            except Exception:time.sleep(1)
        else:raise RuntimeError("ClickHouse did not start")
        def gradle(label,*arguments):
            with (output/(label+".log")).open("w") as log:
                subprocess.run([str(ROOT/"gradlew"),*arguments,"--console=plain"],cwd=ROOT,env=env,
                               stdout=log,stderr=subprocess.STDOUT,check=True,timeout=240)
            print(label+": PASS",flush=True)
        gradle("build",":analytics-example:installDist",":event-ingestion:test",":event-streams:test",":analytics-clickhouse:test","test")
        executable=ROOT/"modules/analytics-example/build/install/analytics-example/bin/analytics-example"
        def command(mode):
            result=subprocess.run([str(executable),mode],cwd=ROOT,env=env,text=True,capture_output=True,timeout=30)
            if result.returncode:raise RuntimeError(mode+": "+result.stdout+result.stderr)
            return result.stdout
        def start(mode):
            log=(output/(mode+".log")).open("a")
            process=subprocess.Popen([str(executable),mode],cwd=ROOT,env=env,stdout=log,stderr=subprocess.STDOUT,start_new_session=True)
            log.close();processes.append(process);return process
        def stop(process):
            if process.poll() is None:
                os.killpg(process.pid,signal.SIGTERM)
                try:process.wait(timeout=20)
                except subprocess.TimeoutExpired:os.killpg(process.pid,signal.SIGKILL);process.wait()
        command("init")
        def storage_sql(sql):
            request=urllib.request.Request(env["ANALYTICS_CLICKHOUSE"],data=sql.encode(),
                headers={"X-ClickHouse-User":"analytics","X-ClickHouse-Key":env["ANALYTICS_PASSWORD"]})
            return urllib.request.urlopen(request,timeout=10).read().decode().strip()
        # Replayed physical rows must actually arrive. Prevent background merging from hiding them.
        storage_sql("SYSTEM STOP MERGES analytics.minute_metrics")
        streams=start("streams");sink=start("sink")
        command("send")
        gradle("database","databaseTest","--tests","*AnalyticsDatabaseTest","--tests","*OrderTransactionDatabaseTest",
               "--tests","*DepositDatabaseTest","--tests","*WithdrawalDatabaseTest","--tests","*WithdrawalTransferDatabaseTest.analyticsRecordsConfirmationAndDurationOnce")
        def report():return [json.loads(line) for line in command("report").splitlines() if line.startswith("{")]
        def await_report(expected):
            for _ in range(60):
                rows=report()
                if any(row["category"]=="PURCHASE" and int(row["event_count"])==expected for row in rows):return rows
                if streams.poll() is not None:raise RuntimeError("Streams stopped: "+(output/"streams.log").read_text()[-4000:])
                time.sleep(1)
            raise RuntimeError("Expected aggregate not available: "+str(rows))
        rows=await_report(1)
        trade=[row for row in rows if row["category"]=="TRADE"]
        for _ in range(30):
            if trade:break
            time.sleep(1);rows=report();trade=[row for row in rows if row["category"]=="TRADE"]
        assert len(trade)==1 and int(trade[0]["event_count"])==1,rows
        assert any(row["category"]=="FEE" and row["unit"]=="TQUOTE" and float(row["amount"])==0.2 for row in rows),rows
        print("Kafka → Streams → ClickHouse + Titan committed trade: PASS",flush=True)
        # Replay all metric snapshots using a new consumer group. FINAL must still return identical totals.
        stop(sink)
        before=int(storage_sql("SELECT count() FROM analytics.minute_metrics"))
        reset=run("docker","exec",broker,"/opt/kafka/bin/kafka-consumer-groups.sh","--bootstrap-server","localhost:19093",
            "--group",prefix+"-clickhouse","--reset-offsets","--all-topics","--to-earliest","--execute")
        assert "Error" not in reset and prefix+".metrics" in reset, reset
        sink=start("sink")
        for _ in range(30):
            if int(storage_sql("SELECT count() FROM analytics.minute_metrics")) >= before*2:break
            time.sleep(1)
        else:raise RuntimeError("Replay did not actually write duplicate snapshots")
        assert report()==rows,"Sink replay changed totals"
        print("ClickHouse replay idempotency: PASS",flush=True)
        stop(streams);streams=start("streams");command("send")
        await_report(2)
        print("Streams restart/state recovery: PASS",flush=True)
        # Confirm store outage cannot advance consumer progress past an unwritten batch.
        run("docker","stop",clickhouse);command("send")
        for _ in range(30):
            if sink.poll() is not None:break
            time.sleep(1)
        assert sink.poll() is not None,"Sink did not stop on storage failure"
        run("docker","start",clickhouse)
        for _ in range(30):
            try:command("report");break
            except Exception:time.sleep(1)
        else:raise RuntimeError("ClickHouse restart failed: "+run("docker","logs","--tail","30",clickhouse))
        sink=start("sink");await_report(3)
        print("ClickHouse outage/restart without lost batch: PASS",flush=True)
        (output/"result.json").write_text(json.dumps({"status":"PASS","checks":["module and app tests","transactional capture","real Kafka/Streams/ClickHouse","sink replay","Streams restart","ClickHouse outage recovery"]},indent=2))
    finally:
        for process in processes:
            if process.poll() is None:
                os.killpg(process.pid,signal.SIGTERM)
                try:process.wait(timeout=20)
                except subprocess.TimeoutExpired:os.killpg(process.pid,signal.SIGKILL);process.wait()
        for name in reversed(names):
            subprocess.run(["docker","rm","-f","-v",name],stdout=subprocess.DEVNULL,check=True)

if __name__=="__main__":main()
