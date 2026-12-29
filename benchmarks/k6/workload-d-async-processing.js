import http from 'k6/http';
import { check, sleep } from 'k6';
import { Trend } from 'k6/metrics';

const asyncCompletionMs = new Trend('async_order_completion_ms', true);

export const options = {
  vus: 20,
  iterations: 200,
  thresholds: {
    http_req_failed: ['rate<0.01'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'http://host.docker.internal:8080';

export function setup() {
  const res = http.post(`${BASE_URL}/api/products`, JSON.stringify({
    name: 'Async Processing SKU',
    description: 'End-to-end Outbox + Kafka + Inventory benchmark',
    price: 19.99,
    availableStock: 100000,
  }), { headers: { 'Content-Type': 'application/json' } });
  check(res, { 'setup product created': (r) => r.status === 201 });
  return { productId: res.json('id') };
}

export default function (data) {
  const start = Date.now();
  const key = `k6-async-${__VU}-${__ITER}-${start}`;
  const createRes = http.post(`${BASE_URL}/api/orders`, JSON.stringify({
    customerId: `cust-async-${__VU}`,
    items: [{ productId: data.productId, quantity: 1 }],
  }), {
    headers: {
      'Content-Type': 'application/json',
      'Idempotency-Key': key,
    },
  });
  check(createRes, { 'accepted 202': (r) => r.status === 202 });
  const orderId = createRes.json('id');

  let status = 'PENDING';
  for (let i = 0; i < 60; i++) {
    const getRes = http.get(`${BASE_URL}/api/orders/${orderId}`);
    if (getRes.status === 200) {
      status = getRes.json('status');
      if (status === 'CONFIRMED' || status === 'FAILED') {
        break;
      }
    }
    sleep(0.1);
  }
  check(status, { 'order reached CONFIRMED': (s) => s === 'CONFIRMED' });
  asyncCompletionMs.add(Date.now() - start);
}
