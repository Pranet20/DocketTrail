import time
from uuid import UUID


def identifier(raw):
    try:
        return str(UUID((raw or b"").decode("ascii")))
    except (UnicodeError, ValueError):
        return None


def process(db, msg, project):
    event = identifier(msg.key())
    trace = identifier(msg.value())
    while True:
        with db, db.cursor() as cur:
            cur.execute("select 1 from signal_outbox where id=%s and trace=%s", (event, trace))
            if cur.fetchone():
                project(cur, event)
                return trace
            cur.execute("""
                insert into isolated_signal(topic,partition_id,position_id,event_id,failures)
                values (%s,%s,%s,%s,1)
                on conflict(topic,partition_id,position_id) do update
                set failures=least(5,isolated_signal.failures+1),
                    isolated_at=case when isolated_signal.failures>=4
                        then coalesce(isolated_signal.isolated_at,now()) end
                returning failures
                """, (msg.topic(), msg.partition(), msg.offset(), event))
            attempts = cur.fetchone()[0]
        if attempts == 5:
            return None
        time.sleep(0.05 * 2 ** (attempts - 1))


def replay(db, topic, partition, offset):
    with db, db.cursor() as cur:
        cur.execute("""
            update isolated_signal i set replayed_at=now()
            where topic=%s and partition_id=%s and position_id=%s
            and isolated_at is not null and replayed_at is null
            and exists(select from signal_outbox where id=i.event_id)
            returning event_id
            """, (topic, partition, offset))
        row = cur.fetchone()
        if not row:
            raise ValueError("No verified event to replay")
        cur.execute("insert into signal_receipt(id) values (%s) on conflict do nothing", row)
        cur.execute("insert into replay_log(event_id) values (%s)", row)


if __name__ == "__main__":
    import argparse
    import psycopg2
    args = argparse.ArgumentParser()
    args.add_argument("topic")
    args.add_argument("partition", type=int)
    args.add_argument("offset", type=int)
    selection = args.parse_args()
    replay(psycopg2.connect(connect_timeout=4), selection.topic, selection.partition, selection.offset)
