set -euo pipefail
db() { docker compose exec -T db "$@"; }
db createdb -U postgres docket_restore
marker=$(db psql -U postgres -d docket -Atq -c 'insert into signal_outbox(trace) values(gen_random_uuid()) returning id')
[[ $marker =~ ^[0-9a-f-]{36}$ ]]
for attempt in {1..60}; do
  count=$(db psql -U postgres -d docket -Atq -c "select count(*) from signal_receipt where id='$marker'")
  if [[ $count == 1 ]]; then break; fi
  sleep 2
done
[[ $count == 1 ]]
db pg_dump -U postgres -Fc docket | db pg_restore -U postgres -e -d docket_restore
db psql -U postgres -d docket_restore -Atq -c "select count(*) from signal_receipt where id='$marker'" | grep -qx 1
curl -fsS --retry 5 'http://127.0.0.1:9090/api/v1/query?query=up' |
  python -c 'import json,sys; assert any(x["metric"]["job"]=="relay" and x["value"][1]=="1" for x in json.load(sys.stdin)["data"]["result"])'
