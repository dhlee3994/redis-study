// 시나리오 C: 서로 다른 사용자 ITERATIONS명이 VUS개 동시 연결로 딜 1에 한 번씩 몰린다.
import exec from 'k6/execution';
import { placeOrder } from './common.js';

export const options = {
  scenarios: {
    burst: {
      executor: 'shared-iterations',
      vus: Number(__ENV.VUS || 200),
      iterations: Number(__ENV.ITERATIONS || 10000),
      maxDuration: '2m',
    },
  },
};

export default function () {
  placeOrder(1, exec.scenario.iterationInTest + 1);
}
