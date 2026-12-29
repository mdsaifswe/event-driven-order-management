import http from 'k6/http';
import { check, sleep } from 'k6';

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
    name: 'Benchmark Product',
    description: 'Read workload target',
    price: 49.99,
    availableStock: 100000,
  }), { headers: { 'Content-Type': 'application/json' } });
  check(res, { 'setup product created': (r) => r.status === 201 });
  return { productId: res.json('id') };
}

export default function (data) {
  const res = http.get(`${BASE_URL}/api/products/${data.productId}`);
  check(res, { 'status is 200': (r) => r.status === 200 });
}
