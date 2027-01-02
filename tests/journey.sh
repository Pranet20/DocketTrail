set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true ]]
docker compose run --rm --no-deps --user 0 --entrypoint sh definitions -c \
  'echo "DocketExercise:0:*:444f434b45545f5343414e5f544553545f4d41524b4552" >/var/lib/clamav/test.ndb'
python -m pip install playwright reportlab
python -m playwright install chromium
TEST_FILING=1 TEST_FINANCE=1 TEST_PORTAL=1 python tests/membership.py
curl -fsS -u "admin:$GRAFANA_PASSWORD" http://127.0.0.1:3000/api/dashboards/uid/docket-health |
  python -c 'import sys,json; assert len(json.load(sys.stdin)["dashboard"]["panels"])==4'
