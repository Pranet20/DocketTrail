import json
import sys
import time
import urllib.parse
import urllib.request

trace = sys.argv[1]
query = urllib.parse.urlencode({"query": '{service="docket-relay"} |= "' + trace + '"'})
for attempt in range(30):
    try:
        with urllib.request.urlopen("http://tempo:3200/api/traces/" + trace.replace("-", ""), timeout=3) as result:
            assert b"notice.creation_to_receipt" in result.read()
        with urllib.request.urlopen("http://loki:3100/loki/api/v1/query_range?" + query, timeout=3) as result:
            entries = json.load(result)["data"]["result"]
            if any(line == "projected trace=" + trace for row in entries for _, line in row["values"]):
                print("PASS correlated trace and log")
                break
    except (OSError, AssertionError):
        pass
    time.sleep(2)
else:
    raise RuntimeError("Missing telemetry")
