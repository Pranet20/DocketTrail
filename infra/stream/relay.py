import observe
import os
from isolation import process

import psycopg2
from confluent_kafka import Consumer, Producer
from prometheus_client import Counter, Gauge, start_http_server

TOPIC = "docket.notice.created.v1"
backlog = Gauge("docket_unpublished", "Waiting signals")
pending = Gauge("docket_unreceived", "Signals without receipts")
errors = Counter("docket_relay_errors", "Relay failures")
isolated = Gauge("docket_quarantined", "Unresolved isolated events")
effects = Counter("docket_receipts", "First observations")
duplicates = Counter("docket_duplicates", "Replayed signals")


def connect():
    return psycopg2.connect(connect_timeout=4, options="-c statement_timeout=5000")


def clients(topic=TOPIC):
    common = {"bootstrap.servers": os.environ["BROKERS"], "log_level": 0}
    producer = Producer({**common, "enable.idempotence": True, "message.timeout.ms": 8000})
    consumer = Consumer({**common, "group.id": topic + ".projection",
                         "enable.auto.commit": False, "auto.offset.reset": "earliest"})
    consumer.subscribe([topic])
    return producer, consumer


def project(cur, event):
    cur.execute("""insert into signal_receipt(id) select id from signal_outbox
                   where id=%s on conflict do nothing""", (event,))
    if cur.rowcount:
        effects.inc()
    else:
        duplicates.inc()


def publish(db, producer, topic=TOPIC, after_ack=None):
    with db, db.cursor() as cur:
        cur.execute("""select id::text,trace::text from signal_outbox where published is null
                       order by created,id limit 25 for update skip locked""")
        batch = cur.fetchall()
        failed = []
        for event, trace in batch:
            if producer is None:
                project(cur, event)
            else:
                producer.produce(topic, key=event, value=trace,
                                 on_delivery=lambda err, msg: failed.append(err) if err else None)
        if producer is not None and (producer.flush(10) or failed):
            raise RuntimeError("Broker acknowledgement incomplete")
        if batch and after_ack:
            after_ack()
        cur.executemany("update signal_outbox set published=now() where id=%s",
                        [(event,) for event, _ in batch])
        return len(batch)


def consume(db, consumer):
    messages = consumer.consume(50, timeout=0.4)
    for msg in messages:
        if msg.error():
            raise RuntimeError("Broker unavailable")
        trace = process(db, msg, project)
        consumer.commit(message=msg, asynchronous=False)
        if trace and observe.enabled() and msg.topic() == TOPIC:
            try:
                with db, db.cursor() as cur:
                    cur.execute("""select s.id::text,s.trace::text,(extract(epoch from s.created)*1e9)::bigint,
                                   (extract(epoch from r.received)*1e9)::bigint from signal_outbox s
                                   join signal_receipt r using(id) where s.id=%s""", (msg.key().decode(),))
                    sample = cur.fetchone()
                if sample and sample[3] >= sample[2]:
                    observe.record(sample)
            except psycopg2.Error:
                observe.dropped.inc()
        print("projected trace=" + trace if trace else "isolated event", flush=True)
    return len(messages)


def measure(db):
    with db, db.cursor() as cur:
        cur.execute("""select count(*) filter(where published is null),
                       count(*) filter(where r.id is null) from signal_outbox s
                       left join signal_receipt r using(id)""")
        waiting, missing = cur.fetchone()
        backlog.set(waiting)
        pending.set(missing)
        cur.execute("select count(*) from isolated_signal where isolated_at is not null and replayed_at is null")
        isolated.set(cur.fetchone()[0])


def main():
    start_http_server(9108)
    producer, consumer = clients()
    db = connect()
    try:
        while True:
            try:
                measure(db)
                publish(db, producer)
                consume(db, consumer)
            except Exception:
                errors.inc()
                print("relay interrupted", flush=True)
                raise
    finally:
        consumer.close()
        db.close()


if __name__ == "__main__":
    main()
