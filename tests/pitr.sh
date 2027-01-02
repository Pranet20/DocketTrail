set -euo pipefail
root=$(mktemp -d)
export PGHOST=$root PGUSER=postgres
mkdir "$root/archive"
initdb -A trust -D "$root/live" >/dev/null
cat >> "$root/live/postgresql.conf" <<CONF
listen_addresses = ''
unix_socket_directories = '$root'
archive_mode = on
archive_command = 'cp %p $root/archive/%f'
CONF
start() { pg_ctl -D "$root/$1" -l "$root/$1.log" -w start || { tail "$root/$1.log"; exit 1; }; }
sql() { psql -XAtq -v ON_ERROR_STOP=1 "$@"; }
start live
sql -c 'create role docket_app'
for migration in $(ls /sql/V*.sql | sort -V); do sql -f "$migration"; done
sql <<'SQL'
insert into firm(code,name,owner,original_name) values ('lab','Exercise','lead','Exercise');
insert into membership(firm_id,subject,role,issuer,id)
select id,'former','ADVOCATE','lead',gen_random_uuid() from firm;
insert into intake_request(firm_id,id,applicant,category,summary)
select id,gen_random_uuid(),'guest','NEW','expired example' from firm;
SQL
pg_basebackup -D "$root/restored" -X none -c fast
sql <<'SQL'
insert into signal_outbox(trace) values(gen_random_uuid());
insert into signal_receipt select id,now() from signal_outbox;
select pg_create_restore_point('before_cleanup');
create table changes as select firm_id,'revoke' as action,id from membership union all select firm_id,'purge',id from intake_request;
delete from membership where subject='former';
delete from intake_request where applicant='guest';
insert into firm(code,name,owner,original_name) values ('later','Later transaction','lead','Later transaction');
SQL
sql -c 'copy changes to stdout' > "$root/markers"
wal=$(sql -c "select pg_walfile_name(pg_current_wal_lsn())")
sql -c 'select pg_switch_wal()'
for i in {1..30}; do
  if [[ -f "$root/live/pg_wal/archive_status/$wal.done" ]]; then break; fi
  sleep 1
done
test -f "$root/live/pg_wal/archive_status/$wal.done"
pg_ctl -D "$root/live" -m fast -w stop
millis() { awk '{printf "%.0f", $1*1000}' /proc/uptime; }
started=$(millis)
cat >> "$root/restored/postgresql.conf" <<CONF
archive_mode = off
restore_command = 'cp $root/archive/%f %p'
recovery_target_name = 'before_cleanup'
recovery_target_action = 'promote'
CONF
touch "$root/restored/recovery.signal"
start restored
for i in {1..30}; do
  if [[ $(sql -c 'select pg_is_in_recovery()') == f ]]; then break; fi
  sleep 1
done
[[ $(sql -c 'select pg_is_in_recovery()') == f ]]
[[ $(sql -c "select count(*) from firm where code='later'") == 0 ]]
[[ $(sql -c 'select count(*) from membership') == 1 ]]
[[ $(sql -c 'select count(*) from intake_request') == 1 ]]
sql <<SQL
begin;
create temporary table markers(firm uuid, action text, target uuid);
copy markers from '$root/markers';
delete from membership m using markers r where r.action='revoke' and m.firm_id=r.firm and m.id=r.target;
delete from intake_request i using markers r where r.action='purge' and i.firm_id=r.firm and i.id=r.target;
commit;
SQL
[[ $(sql -c 'select count(*) from membership') == 0 ]]
[[ $(sql -c 'select count(*) from intake_request') == 0 ]]
[[ $(sql -c 'select count(*) from signal_receipt') == 1 ]]
echo "PASS restore and reconciliation ms=$(( $(millis) - started )), receipts lost=0, post-target sentinel excluded"
pg_ctl -D "$root/restored" -m fast -w stop
