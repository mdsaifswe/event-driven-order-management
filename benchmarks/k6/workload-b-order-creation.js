import http from 'k6/http';
import { check } from 'k6';

export const options = {
  vus: 50,
  duration: '30s',
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(99)<200'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'http://host.docker.internal:8080';

export function setup() {
  const res = http.post(`${BASE_URL}/api/products`, JSON.stringify({
    name: 'Order Benchmark SKU',
    description: 'High stock for write benchmark',
    price: 25.00,
    availableStock: 1000000,
  }), { headers: { 'Content-Type': 'application/json' } });
  check(res, { 'setup product created': (r) => r.status === 201 });
  return { productId: res.json('id') };
}

export default function (data) {
  const key = `k6-${__VU}-${__ITER}-${Date.now()}`;
  const res = http.post(`${BASE_URL}/api/orders`, JSON.stringify({
    customerId: `cust-${__VU}`,
    items: [{ productId: data.productId, quantity: 1 }],
  }), {
    headers: {
      'Content-Type': 'application/json',
      'Idempotency-Key': key,
    },
  });
  check(res, { 'accepted 202': (r) => r.status === 202 });
}
