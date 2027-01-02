set -euo pipefail
base=http://127.0.0.1:5173
curl -fsSI "$base/" | grep -qi '^content-security-policy:'
for path in actuator/prometheus v1/internal/receipts/example; do
  [[ $(curl -s -o /dev/null -w '%{http_code}' "$base/$path") == 404 ]]
done
for i in {1..6}; do
  code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$base/v1/portal/intake")
  [[ $code == 403 || $code == 401 || $code == 429 ]]
done
[[ $code == 429 ]]
db() { docker compose exec -T db psql -U postgres -d docket -Atq -v ON_ERROR_STOP=1 -c "$1"; }
docker compose kill -s SIGKILL relay
docker compose stop relay
db "insert into signal_outbox(trace) select gen_random_uuid() from generate_series(1,50)"
curl -fsS "$base/v1/system/ready"
docker compose start relay
for i in {1..60}; do
  missing=$(db "select count(*) from signal_outbox s left join signal_receipt r using(id) where r.id is null")
  if [[ $missing == 0 ]]; then break; fi
  sleep 2
done
[[ $missing == 0 ]]
echo 'PASS relay loss, 50 queued events reconciled'
event=$(db "insert into signal_outbox(trace,published) values(gen_random_uuid(),now()) returning id")
[[ $event =~ ^[a-f0-9-]{36}$ ]]
db "insert into isolated_signal values('test',0,7,'$event',5,now(),null)"
run() { docker compose exec -T "$@" relay python isolation.py test 0 7; }
export PGPASSWORD="$MIGRATOR_PASSWORD"
if run; then exit 1; fi
run -e PGUSER=postgres -e PGPASSWORD -e PGOPTIONS='-c role=docket_operator'
if run -e PGUSER=postgres -e PGPASSWORD -e PGOPTIONS='-c role=docket_operator'; then exit 1; fi
[[ $(db "select count(*) from replay_log l join signal_receipt r on r.id=l.event_id where r.id='$event'") == 1 ]]
db "analyze signal_outbox; explain (analyze,buffers) select id from signal_outbox where published is null order by created,id limit 25"
curl -fsS 'http://127.0.0.1:9090/api/v1/query?query=up' |
  python -c 'import json,sys; assert any(x["metric"]["job"]=="core" and x["value"][1]=="1" for x in json.load(sys.stdin)["data"]["result"])'
