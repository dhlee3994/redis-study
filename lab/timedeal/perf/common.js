import http from 'k6/http';
import { Counter, Trend } from 'k6/metrics';

const APP = __ENV.APP || 'http://localhost:8080';
const PRICE = Number(__ENV.PRICE || 10000);

// 응답 종류별 개수와 지연. k6 기본 http_req_duration은 성공·거절을 섞어 버려 따로 센다.
const kinds = { 201: 'created', 200: 'existing', 409: 'rejected' };
const counters = {};
const trends = {};
for (const k of ['created', 'existing', 'rejected', 'other']) {
  counters[k] = new Counter(`res_${k}`);
  trends[k] = new Trend(`dur_${k}`, true);
}

export function placeOrder(dealId, userId) {
  const res = http.post(`${APP}/deals/${dealId}/orders`, JSON.stringify({ price: PRICE }), {
    headers: { 'Content-Type': 'application/json', 'X-User-Id': String(userId) },
    tags: { name: 'POST /deals/{id}/orders' },
  });
  const kind = kinds[res.status] || 'other';
  counters[kind].add(1);
  trends[kind].add(res.timings.duration);
  return res;
}
