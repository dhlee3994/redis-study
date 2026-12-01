// 시나리오 A·B·D: 고정 VU가 쉬지 않고 주문한다.
//   VUS, DURATION   부하 크기
//   DEALS           요청을 나눌 딜 수(딜 id 1..DEALS를 돌아가며)
//   DUP_RATIO       이미 산 사용자(1..EXISTING_USERS)가 딜 1에 다시 요청하는 비율
import exec from 'k6/execution';
import { placeOrder } from './common.js';

const DEALS = Number(__ENV.DEALS || 1);
const DUP_RATIO = Number(__ENV.DUP_RATIO || 0);
const EXISTING_USERS = Number(__ENV.EXISTING_USERS || 0);

export const options = {
  scenarios: {
    load: {
      executor: 'constant-vus',
      vus: Number(__ENV.VUS || 10),
      duration: __ENV.DURATION || '30s',
    },
  },
};

export default function () {
  const vu = exec.vu.idInTest;
  const iter = exec.vu.iterationInInstance;

  if (DUP_RATIO > 0 && Math.random() < DUP_RATIO) {
    placeOrder(1, 1 + Math.floor(Math.random() * EXISTING_USERS));
    return;
  }
  // 새 사용자 id는 1e7 이상이라 미리 넣은 사용자(1..EXISTING_USERS)와 겹치지 않는다
  const userId = 10_000_000 + vu * 1_000_000 + iter;
  placeOrder(((vu + iter) % DEALS) + 1, userId);
}
