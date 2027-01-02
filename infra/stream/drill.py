import os
import time
from uuid import uuid4

import relay
from confluent_kafka.admin import AdminClient, NewTopic

if os.environ["PGDATABASE"] != "docket_drill":
    raise RuntimeError("Use a disposable docket_drill database")
db = relay.connect()
with db, db.cursor() as cur:
    cur.execute("create temporary table signal_outbox(id uuid primary key default gen_random_uuid(), trace uuid, created timestamptz default now(), published timestamptz)")
    cur.execute("create temporary table signal_receipt(id uuid primary key)")
    cur.execute("create temporary table isolated_signal(topic text,partition_id int,position_id bigint,event_id uuid,failures int,isolated_at timestamptz,replayed_at timestamptz,primary key(topic,partition_id,position_id))")
topic = "drill-" + str(uuid4())
admin = AdminClient({"bootstrap.servers": os.environ["BROKERS"]})
admin.create_topics([NewTopic(topic, 1, 1)])[topic].result(20)
producer, consumer = relay.clients(topic)


def crash():
    raise InterruptedError("Injected failure after acknowledgement")


def load():
    with db, db.cursor() as cur:
        cur.execute("truncate pg_temp.signal_receipt,pg_temp.signal_outbox")
        cur.execute("insert into signal_outbox(trace) select gen_random_uuid() from generate_series(1,25)")


def verify():
    relay.measure(db)
    with db, db.cursor() as cur:
        cur.execute("select count(*) from signal_receipt")
        assert cur.fetchone()[0] == 25


try:
    for mode in ("direct", "broker", "replay"):
        load()
        start = time.monotonic()
        if mode == "replay":
            try:
                relay.publish(db, producer, topic, crash)
            except InterruptedError:
                pass
        relay.publish(db, None if mode == "direct" else producer, topic)
        remaining = {"direct": 0, "broker": 25, "replay": 50}[mode]
        while remaining and time.monotonic() - start < 40:
            remaining -= relay.consume(db, consumer)
        assert remaining == 0
        verify()
        print(mode, round(time.monotonic() - start, 3), "seconds", flush=True)
    with db, db.cursor() as cur:
        cur.execute("insert into signal_outbox(trace) values(gen_random_uuid()) returning id::text,trace::text")
        event, trace = cur.fetchone()
    producer.produce(topic, key=event, value="unparseable")
    producer.produce(topic, key=event, value=trace)
    assert producer.flush(10) == 0
    end = time.monotonic() + 30
    count = 0
    while count < 2 and time.monotonic() < end:
        count += relay.consume(db, consumer)
    with db, db.cursor() as cur:
        cur.execute("select failures from isolated_signal where isolated_at is not null")
        assert cur.fetchall() == [(5,)]
        cur.execute("select count(*) from signal_receipt where id=%s", (event,))
        assert cur.fetchone()[0] == 1
    print("PASS isolated after five failures and processed successor")
finally:
    consumer.close()
    db.close()
    admin.delete_topics([topic])[topic].result(20)
