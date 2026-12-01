"""results/<이름>/ 아래 기록을 표 한 줄로 요약한다. 사용: python3 report.py results/A-*"""
import csv, json, re, sys
from pathlib import Path

def timer(path):
    """timedeal_order_place_seconds 의 결과별 count/sum"""
    out = {}
    for line in Path(path).read_text().splitlines():
        m = re.match(r'timedeal_order_place_seconds_(count|sum)\{.*result="(\w+)".*\} (\S+)', line)
        if m:
            out.setdefault(m[2], {})[m[1]] = float(m[3])
    return out

def acquire(path):
    """hikaricp_connections_acquire_seconds 의 count/sum"""
    out = {}
    for line in Path(path).read_text().splitlines():
        m = re.match(r'hikaricp_connections_acquire_seconds_(count|sum)\{.*\} (\S+)', line)
        if m:
            out[m[1]] = float(m[2])
    return out

def row(d):
    if (d / 'FAILED').exists():
        return {'run': d.name, 'FAILED': (d / 'FAILED').read_text().strip()}
    s = json.loads((d / 'k6-summary.json').read_text())['metrics']
    dur = s['http_req_duration']
    reqs = s['http_reqs']
    cnt = lambda k: int(s.get(f'res_{k}', {}).get('count', 0))
    samples = list(csv.DictReader(open(d / 'samples.csv')))
    num = lambda k: [float(r[k]) for r in samples if r[k] not in ('', '-1')]
    waiters, pending = num('pg_lock_waiters'), num('hikari_pending')
    b, a = timer(d / 'metrics-before.txt'), timer(d / 'metrics-after.txt')
    server = {}
    for k in a:
        c = a[k]['count'] - b.get(k, {}).get('count', 0)
        if c:
            server[k] = f"{int(c)}건 avg {(a[k]['sum'] - b.get(k, {}).get('sum', 0)) / c * 1000:.1f}ms"
    ab, aa = acquire(d / 'metrics-before.txt'), acquire(d / 'metrics-after.txt')
    acq_n = aa['count'] - ab['count']
    acq_ms = (aa['sum'] - ab['sum']) / acq_n * 1000 if acq_n else 0
    pb = list(map(int, (d / 'pg-before.txt').read_text().split('|')))
    pa = list(map(int, (d / 'pg-after.txt').read_text().split('|')))
    return {
        'run': d.name,
        'rps': round(reqs['rate']),
        'p50': round(dur['p(50)'], 1), 'p95': round(dur['p(95)'], 1), 'p99': round(dur['p(99)'], 1), 'max': round(dur['max'], 1),
        'created': cnt('created'), 'existing': cnt('existing'), 'rejected': cnt('rejected'), 'other': cnt('other'),
        'lock_wait_avg/max': f"{sum(waiters)/max(len(waiters),1):.1f}/{max(waiters, default=0):.0f}",
        'p99_by_result': {k: round(s[f'dur_{k}']['p(99)'], 1) for k in ('created', 'existing', 'rejected') if f'dur_{k}' in s and cnt(k)},
        'hikari_acquire': f"{int(acq_n)}회 avg {acq_ms:.1f}ms",
        'hikari_pending_avg/max': f"{sum(pending)/max(len(pending),1):.1f}/{max(pending, default=0):.0f}",
        'pg_commit/rollback': f"{pa[0]-pb[0]}/{pa[1]-pb[1]}",
        'server_by_result': server,
        'consistency': json.loads((d / 'consistency.json').read_text()),
    }

for p in sys.argv[1:]:
    # 기록이 빠진 실행 하나 때문에 나머지 요약이 끊기지 않게 한다
    try:
        r = row(Path(p))
    except Exception as e:
        r = {'run': Path(p).name, 'ERROR': f'{type(e).__name__}: {e}'}
    print(json.dumps(r, ensure_ascii=False))
