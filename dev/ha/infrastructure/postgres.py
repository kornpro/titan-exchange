"""동기 복제 → 옛 주 DB 차단 → 승격 → 새 동기 복제본 준비 → 쓰기 재개."""
import time
import subprocess
from lab import Lab, wait, command

IMAGE = 'postgres:18.1'


def verify():
    with Lab('postgres') as lab:
        primary = lab.create('primary', IMAGE, options=('--memory', '384m', '-e',
            'POSTGRES_HOST_AUTH_METHOD=trust', '-e', 'POSTGRES_DB=titan_ha_lab'))
        lab.start(primary)

        def sql(node, statement):
            return lab.exec(node, 'psql', '-U', 'postgres', '-d', 'titan_ha_lab',
                            '-v', 'ON_ERROR_STOP=1', '-Atc', statement)

        wait(lambda: sql(primary, 'SELECT 1') == '1')
        sql(primary, 'CREATE ROLE replica LOGIN REPLICATION')
        lab.exec(primary, 'sh', '-c', 'echo "host replication replica all trust" >> "$PGDATA/pg_hba.conf"')
        sql(primary, 'SELECT pg_reload_conf()')
        sql(primary, 'CREATE TABLE receipts (request_id text PRIMARY KEY, amount integer NOT NULL)')

        def replica(short, source):
            node = lab.create(short, IMAGE, 'bash', '-ec',
                'pg_basebackup -h ' + lab.ip(source) + ' -U replica -D /tmp/standby -R -X stream; '
                'exec postgres -D /tmp/standby -c primary_conninfo="host=' + lab.ip(source)
                + ' user=replica application_name=' + short + '"',
                options=('--memory', '384m', '--user', 'postgres'))
            lab.start(node)
            wait(lambda: sql(node, 'SELECT pg_is_in_recovery()') == 't')
            return node

        standby = replica('standby', primary)
        sql(primary, "ALTER SYSTEM SET synchronous_standby_names = 'FIRST 1 (standby)'")
        sql(primary, "ALTER SYSTEM SET synchronous_commit = 'remote_apply'")
        sql(primary, 'SELECT pg_reload_conf()')
        wait(lambda: sql(primary, "SELECT count(*) FROM pg_stat_replication WHERE sync_state='sync'") == '1')
        sql(primary, "INSERT INTO receipts VALUES ('same-request',100)")
        assert sql(standby, 'SELECT sum(amount) FROM receipts') == '100'
        lab.checked('acknowledged-write-replayed-on-synchronous-standby', rows=1)
        sql(standby, 'SELECT pg_wal_replay_pause()')
        pending = subprocess.Popen(['docker','exec',primary,'psql','-U','postgres','-d','titan_ha_lab',
                                    '-v','ON_ERROR_STOP=1','-c',"INSERT INTO receipts VALUES ('wait-for-replica',25)"],
                                   stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        try:
            wait(lambda: sql(primary, "SELECT count(*) FROM pg_stat_activity WHERE wait_event='SyncRep'") == '1')
            assert pending.poll() is None, '복제 적용 전에 성공으로 응답했습니다.'
        finally:
            sql(standby, 'SELECT pg_wal_replay_resume()')
        output, _ = pending.communicate(timeout=20)
        assert pending.returncode == 0, output
        assert sql(standby, 'SELECT sum(amount) FROM receipts') == '125'
        lab.checked('write-waits-until-standby-applies')
        # 옛 primary가 살아 있지만 통신이 끊긴 경우에도 먼저 확실히 차단합니다.
        started = time.monotonic()
        command('docker', 'network', 'disconnect', lab.id, primary)
        assert sql(primary, 'SELECT pg_is_in_recovery()') == 'f'
        lab.fence(primary)
        assert sql(standby, 'SELECT pg_promote(true, 30)') == 't'
        wait(lambda: sql(standby, 'SELECT pg_is_in_recovery()') == 'f')
        assert sql(standby, 'SELECT sum(amount) FROM receipts') == '125'
        replacement = replica('replacement', standby)
        sql(standby, "ALTER SYSTEM SET synchronous_standby_names = 'FIRST 1 (replacement)'")
        sql(standby, 'SELECT pg_reload_conf()')
        wait(lambda: sql(standby, "SELECT count(*) FROM pg_stat_replication WHERE sync_state='sync'") == '1')
        sql(standby, "INSERT INTO receipts VALUES ('same-request',100) ON CONFLICT DO NOTHING")
        sql(standby, "INSERT INTO receipts VALUES ('next-request',50)")
        assert sql(replacement, 'SELECT count(*) || \':\' || sum(amount) FROM receipts') == '3:175'
        lab.checked('fence-promote-replicate-resume', acknowledged_lost=0, duplicate_rows=0,
                    resume_ms=round((time.monotonic()-started)*1000))


if __name__ == '__main__':
    verify()
