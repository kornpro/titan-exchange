#!/usr/bin/env bash
set -euo pipefail
mkdir -p /var/lib/postgresql/18
install -d -o postgres -g postgres -m 700 /titan-cold/history
chown postgres:postgres /var/lib/postgresql/18
if [ ! -f "$PGDATA/PG_VERSION" ]; then
  # Only our incomplete bootstrap directory is replaceable. Never erase an existing replica.
  bootstrap=/var/lib/postgresql/18/titan-bootstrap
  rm -rf "$bootstrap"
  install -d -o postgres -g postgres -m 700 "$bootstrap"
  export PGPASSWORD="$REPLICATION_PASSWORD"
  gosu postgres pg_basebackup -h postgres -U titan_replicator -D "$bootstrap" -X stream -R -S titan_read_replica
  unset PGPASSWORD
  mv "$bootstrap" "$PGDATA"
fi
[ -f "$PGDATA/standby.signal" ] || { echo 'Expected a standby; refusing to start a promoted database'; exit 1; }
printf 'postgres:5432:replication:titan_replicator:%s\n' "$REPLICATION_PASSWORD" > "$PGDATA/titan.pgpass"
chown postgres:postgres "$PGDATA/titan.pgpass"
chmod 600 "$PGDATA/titan.pgpass"
# Keep connection credentials out of command arguments and logs.
printf "primary_conninfo = 'host=postgres port=5432 user=titan_replicator passfile=%s/titan.pgpass application_name=titan_read_replica'\nprimary_slot_name = 'titan_read_replica'\n" "$PGDATA" > "$PGDATA/postgresql.auto.conf"
chown postgres:postgres "$PGDATA/postgresql.auto.conf"
unset REPLICATION_PASSWORD
exec gosu postgres postgres -D "$PGDATA" -c shared_buffers=256MB -c max_connections=60 -c max_worker_processes=8 -c hot_standby=on -c shared_preload_libraries=pg_stat_statements -c max_standby_streaming_delay=5s
