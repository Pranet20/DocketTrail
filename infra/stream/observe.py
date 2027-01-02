import json
import os
import queue
import threading
import time
import urllib.request

from prometheus_client import Counter

work = queue.Queue(maxsize=256)
dropped = Counter("docket_telemetry_dropped", "Observations dropped or export attempts failed")


def post(url, body):
    data = json.dumps(body).encode()
    request = urllib.request.Request(url, data, {"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=2) as response:
        response.read(1024)


def export():
    while True:
        event, trace, start, end = work.get()
        span = {"traceId": trace.replace("-", ""), "spanId": event.replace("-", "")[:16],
                "name": "notice.creation_to_receipt", "kind": 1,
                "startTimeUnixNano": str(start), "endTimeUnixNano": str(end)}
        resource = {"attributes": [{"key": "service.name", "value": {"stringValue": "docket-relay"}}]}
        batch = {"resourceSpans": [{"resource": resource, "scopeSpans": [{"spans": [span]}]}]}
        log = {"streams": [{"stream": {"service": "docket-relay"},
                            "values": [[str(time.time_ns()), "projected trace=" + trace]]}]}
        for url, body in (("http://tempo:4318/v1/traces", batch), ("http://loki:3100/loki/api/v1/push", log)):
            try:
                post(url, body)
            except OSError:
                dropped.inc()


def record(data):
    try:
        work.put_nowait(data)
    except queue.Full:
        dropped.inc()


def enabled():
    return os.getenv("SIGNAL_OBSERVATION") == "1"


if enabled():
    threading.Thread(target=export, daemon=True).start()
