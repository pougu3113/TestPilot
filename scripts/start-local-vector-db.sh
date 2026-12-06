#!/usr/bin/env bash
set -euo pipefail

root="$HOME/.local/share/testpilot-pg"
distribution="$root/root/usr"
bin="$distribution/lib/postgresql/18/bin"
share="$distribution/share/postgresql/18"
data="$root/data"
socket="$root/socket"
port=15432
export LD_LIBRARY_PATH="$distribution/lib/x86_64-linux-gnu"
umask 077
mkdir -p "$socket"

if [[ ! -x "$bin/postgres" ]]; then
  echo 'The portable PostgreSQL packages are missing from the TestPilot WSL directory.' >&2
  exit 1
fi

if [[ ! -f "$root/app-password" ]]; then
  openssl rand -hex 24 > "$root/app-password"
fi
if [[ ! -f "$data/PG_VERSION" ]]; then
  "$bin/initdb" -D "$data" -L "$share" --username="$(id -un)" \
    --auth-local=peer --auth-host=scram-sha-256 --pwfile="$root/app-password" --no-locale -E UTF8
fi
if ! "$bin/pg_ctl" -D "$data" status >/dev/null; then
  "$bin/pg_ctl" -D "$data" -l "$root/postgres.log" \
    -o "-p $port -h 127.0.0.1 -k $socket" -w start
fi

export TESTPILOT_LOCAL_DB_PASSWORD="$(cat "$root/app-password")"
"$bin/psql" -X -h "$socket" -p "$port" -d postgres -v ON_ERROR_STOP=1 <<'SQL'
\getenv app_password TESTPILOT_LOCAL_DB_PASSWORD
SELECT format('CREATE ROLE testpilot LOGIN PASSWORD %L', :'app_password')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'testpilot') \gexec
SELECT 'CREATE DATABASE testpilot OWNER testpilot'
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'testpilot') \gexec
SQL
"$bin/psql" -X -h "$socket" -p "$port" -d testpilot -v ON_ERROR_STOP=1 \
  -c 'CREATE EXTENSION IF NOT EXISTS vector; CREATE EXTENSION IF NOT EXISTS hstore; CREATE EXTENSION IF NOT EXISTS "uuid-ossp";'
echo "TestPilot PostgreSQL is listening on WSL loopback port $port."
