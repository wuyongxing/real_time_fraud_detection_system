import http from 'k6/http';
import { check } from 'k6';

const baseUrl = __ENV.BASE_URL || 'http://127.0.0.1:8080';
const fraudRatio = Number(__ENV.FRAUD_RATIO || '0.1');
const rate = Number(__ENV.RATE || '100');
const duration = __ENV.DURATION || '2m';
const runPrefix = __ENV.RUN_PREFIX || 'load';

export const options = {
  scenarios: {
    transaction_load: {
      executor: 'constant-arrival-rate',
      rate: rate,
      timeUnit: '1s',
      duration: duration,
      preAllocatedVUs: Math.max(20, Math.ceil(rate / 2)),
      maxVUs: Math.max(50, rate * 2),
      exec: 'sendTransaction',
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<200'],
    checks: ['rate>0.99'],
  },
};

export function sendTransaction() {
  const runId = `${__VU}-${__ITER}-${Date.now()}`;
  const transactionId = `${runPrefix}-${runId}`;
  const isFraud = Math.random() < fraudRatio;
  const payload = JSON.stringify({
    transactionId: transactionId,
    accountId: isFraud ? 'acct-load-fraud' : 'acct-load-clean',
    amount: isFraud ? 15000.0 : 125.0,
    currency: 'USD',
    merchantId: 'merchant-load',
    merchantCategory: 'retail',
    countryCode: 'US',
    occurredAt: new Date().toISOString(),
  });
  const response = http.post(`${baseUrl}/api/v1/transactions`, payload, {
    headers: {
      'Content-Type': 'application/json',
      'X-Correlation-ID': `k6-${runId}`,
    },
    tags: { endpoint: 'transactions' },
  });
  check(response, {
    'status is 202': (r) => r.status === 202,
  });
}
