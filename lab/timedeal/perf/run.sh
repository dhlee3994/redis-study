#!/usr/bin/env bash
# 실행 한 번: 시드 → 샘플러 시작 → k6 → 샘플러 종료 → 판정·기록
# 사용: [APP=http://...] perf/run.sh <이름> <딜 수> <재고> <k6 스크립트> [KEY=VALUE ...]
#   EXISTING_USERS=N   딜 1에 사용자 1..N의 주문을 미리 넣는다
#   EXPECT_CREATED=N   생성(201) 건수가 정확히 N이어야 성공으로 본다
#   그 밖의 KEY=VALUE는 k6 환경변수로 넘긴다. 앱 주소는 APP 환경변수 한 곳에서만 정한다.
# -E: 함수 안에서 난 실패에도 ERR trap이 걸리게 한다(시드 실패 사유 기록)
set -Eeuo pipefail
cd "$(dirname "$0")"
source ./lib.sh

name=$1 deals=$2 stock=$3 script=$4
shift 4

# 이름은 results/ 아래 폴더 하나. 기존 결과를 덮거나 지우지 않는다.
if [[ ! $name =~ ^[A-Za-z0-9_][A-Za-z0-9._-]*$ ]]; then
  echo "실행 이름은 영문·숫자·._-로 된 폴더 이름 하나여야 합니다: $name" >&2; exit 1
fi
out=results/$name
if [[ -e $out ]]; then
  echo "이미 있는 실행 이름입니다: $out (다른 이름을 쓰세요)" >&2; exit 1
fi

existing_users=0 expect_created=""
k6_env=(-e "APP=$APP" -e "DEALS=$deals" -e "PRICE=$DEAL_PRICE")
for kv in "$@"; do
  case $kv in
    APP=*) echo "앱 주소는 인자가 아니라 APP 환경변수로 정합니다" >&2; exit 1 ;;
    EXISTING_USERS=*) existing_users=${kv#EXISTING_USERS=} ;;
    EXPECT_CREATED=*) expect_created=${kv#EXPECT_CREATED=}; continue ;;
  esac
  k6_env+=(-e "$kv")
done

[[ -f $script ]] || { echo "k6 스크립트가 없습니다: $script" >&2; exit 1; }
# 앱이 떠 있지 않으면 DB를 비우기 전에 멈춘다
curl -sf "$APP/actuator/health" >/dev/null || { echo "앱($APP)이 응답하지 않습니다" >&2; exit 1; }

mkdir -p "$out"
fail() {
  echo "$*" >>"$out/FAILED"
  echo "$name 실패: $*" >&2
  exit 1
}
# 판정 전에 어떤 명령이든 실패하면 사유를 남긴다
trap 'echo "명령 실패(run.sh:$LINENO)" >>"$out/FAILED"' ERR

seed_deals "$deals" "$stock"
if ((existing_users > 0)); then seed_existing_orders "$existing_users"; fi

scrape >"$out/metrics-before.txt"
pg_xact >"$out/pg-before.txt"
sample_loop "$out/samples.csv" &
sampler=$!
trap 'kill $sampler 2>/dev/null || true' EXIT

k6_status=0
k6 run --quiet "${k6_env[@]}" \
  --summary-trend-stats "avg,p(50),p(95),p(99),max" \
  --summary-export "$out/k6-summary.json" \
  "$script" >"$out/k6.log" 2>&1 || k6_status=$?

kill $sampler 2>/dev/null || true
((k6_status == 0)) || fail "k6 종료 코드 $k6_status (k6.log 참고)"

scrape >"$out/metrics-after.txt"
pg_xact >"$out/pg-after.txt"
check_consistency >"$out/consistency.json"

reasons=$(python3 verify.py "$out" "$existing_users" "$expect_created") || fail "$reasons"
echo "$name 완료: $(cat "$out/consistency.json")"
