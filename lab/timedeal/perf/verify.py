"""실행 하나의 판정. 실패 사유를 한 줄씩 출력하고 사유가 있으면 1로 끝난다.
사용: python3 verify.py <결과 디렉터리> <미리 넣은 주문 수> [기대 생성 건수]"""
import json, re, sys
from pathlib import Path

d, existing = Path(sys.argv[1]), int(sys.argv[2])
expect_created = int(sys.argv[3]) if len(sys.argv) > 3 and sys.argv[3] else None

m = json.loads((d / 'k6-summary.json').read_text())['metrics']
cnt = lambda k: int(m.get(f'res_{k}', {}).get('count', 0))
responses = int(m['http_reqs']['count'])
c = json.loads((d / 'consistency.json').read_text())

def timer_count(f):
    return sum(float(x) for x in re.findall(r'^timedeal_order_place_seconds_count\{.*\} (\S+)$', (d / f).read_text(), re.M))

reasons = []
if cnt('other'):
    reasons.append(f"201·200·409 외 응답 {cnt('other')}건")
if c['mismatched_deals'] or c['oversold_deals']:
    reasons.append(f"재고 정합성 위반 {c}")
if cnt('created') != c['orders'] - existing:
    reasons.append(f"201 응답 {cnt('created')}건과 DB에 새로 생긴 주문 {c['orders'] - existing}건이 다름")
timed = timer_count('metrics-after.txt') - timer_count('metrics-before.txt')
if int(timed) != responses:
    reasons.append(f"서버 타이머 기록 {int(timed)}건과 응답 {responses}건이 다름(타이머 누락 의심)")
if expect_created is not None and cnt('created') != expect_created:
    reasons.append(f"생성 {cnt('created')}건, 기대 {expect_created}건")

print('; '.join(reasons))
sys.exit(1 if reasons else 0)
