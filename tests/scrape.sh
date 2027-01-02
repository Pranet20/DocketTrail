set -euo pipefail
for attempt in {1..20}; do
  if curl -fsS 'http://127.0.0.1:9090/api/v1/query?query=up' |
    python -c 'import json,sys; sys.exit(not {"core","relay"}.issubset({x["metric"]["job"] for x in json.load(sys.stdin)["data"]["result"] if x["value"][1]=="1"}))'
  then
    echo "PASS API and relay scrapes"
    exit 0
  fi
  sleep 3
done
docker compose logs --tail 12 relay
curl -fsS 'http://127.0.0.1:9090/api/v1/query?query=up'
exit 1
