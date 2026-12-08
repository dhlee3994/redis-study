#!/usr/bin/env bash
# 성능 테스트 공통 함수. Postgres 컨테이너와 실행 중인 애플리케이션(localhost:8080)을 전제로 한다.
set -euo pipefail

PG_CONTAINER=${PG_CONTAINER:-timedeal-postgres-1}
REDIS_CONTAINER=${REDIS_CONTAINER:-timedeal-redis-1}
APP=${APP:-http://localhost:8080}
DEAL_PRICE=10000

redis_q() {
  docker exec -i "$REDIS_CONTAINER" redis-cli "$@" >/dev/null
}

psql_q() {
  docker exec -i "$PG_CONTAINER" psql -U dhlee -d timedeal -v ON_ERROR_STOP=1 -qAt -c "$1"
}

# 딜과 주문을 비우고 딜 N개를 같은 재고로 만든다. 딜 id는 1..N이 된다.
seed_deals() {
  local deals=$1 stock=$2
  psql_q "truncate orders, time_deals restart identity;
    insert into time_deals (product_id, deal_price, total_quantity, remaining_quantity, start_at, end_at)
    select g, $DEAL_PRICE, $stock, $stock, now() - interval '1 hour', now() + interval '1 day'
    from generate_series(1, $deals) g;"
  # VACUUM은 트랜잭션 블록 안에서 못 돌므로 따로 실행
  psql_q "vacuum analyze time_deals"
  # DB를 비웠으므로 구매자 목록과 재고도 비운다(남아 있으면 지운 주문을 가리킨다)
  redis_q FLUSHDB
  # 딜을 열 때 Redis 재고를 미리 채운다. 비워 두면 첫 요청들이 DB에서 채우느라 측정 시작 구간이 달라진다.
  redis_q MSET $(for i in $(seq 1 "$deals"); do echo "timedeal:deal:$i:stock $stock"; done)
  psql_q "vacuum analyze orders"
}

# 딜 1에 사용자 1..N의 주문을 미리 넣는다(시나리오 D의 '이미 산 사용자').
seed_existing_orders() {
  local users=$1
  psql_q "insert into orders (deal_id, user_id, paid_price, created_at)
    select 1, g, $DEAL_PRICE, now() from generate_series(1, $users) g;
    update time_deals set remaining_quantity = remaining_quantity - $users where id = 1;"
  # 앱으로 주문했다면 구매자 목록에도 있었을 것이므로 같이 넣는다
  redis_q SADD timedeal:deal:1:buyers $(seq 1 "$users")
  redis_q DECRBY timedeal:deal:1:stock "$users"
  psql_q "vacuum analyze orders"
}

# 정합성: 딜마다 remaining = total - 주문 수 인가, 재고를 넘겨 판 딜이 있는가
check_consistency() {
  psql_q "select
      count(*) filter (where d.remaining_quantity <> d.total_quantity - coalesce(o.cnt, 0)) as mismatched_deals,
      count(*) filter (where coalesce(o.cnt, 0) > d.total_quantity) as oversold_deals,
      coalesce(sum(o.cnt), 0) as orders
    from time_deals d
    left join (select deal_id, count(*) cnt from orders group by deal_id) o on o.deal_id = d.id;" |
    awk -F'|' '{printf "{\"mismatched_deals\":%s,\"oversold_deals\":%s,\"orders\":%s}\n",$1,$2,$3}'
}

pg_xact() {
  psql_q "select xact_commit, xact_rollback from pg_stat_database where datname = 'timedeal';"
}

scrape() {
  curl -sf "$APP/actuator/prometheus"
}

# 1초마다 PG 락 대기 세션 수와 Hikari 커넥션 상태를 CSV로 남긴다.
sample_loop() {
  local out=$1
  echo "epoch,pg_lock_waiters,hikari_active,hikari_pending" >"$out"
  while true; do
    local waiters metrics active pending
    waiters=$(psql_q "select count(*) from pg_stat_activity where datname = 'timedeal' and wait_event_type = 'Lock';" || echo -1)
    metrics=$(scrape || true)
    active=$(grep '^hikaricp_connections_active{' <<<"$metrics" | awk '{print $2}' || true)
    pending=$(grep '^hikaricp_connections_pending{' <<<"$metrics" | awk '{print $2}' || true)
    echo "$(date +%s),$waiters,${active:-},${pending:-}" >>"$out"
    sleep 1
  done
}
