import http from 'k6/http';
import exec from 'k6/execution';
import { check, fail } from 'k6';
import { Counter } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';

const ordersCreated201 = new Counter('orders_created_201');
const ordersConflict409 = new Counter('orders_conflict_409');
const ordersError5xx = new Counter('orders_error_5xx');

export const options = {
  setupTimeout: '120s',
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(90)', 'p(95)', 'p(99)'],
  scenarios: {
    flash_checkout: {
      executor: 'shared-iterations',
      vus: 50,
      iterations: 200,
      maxDuration: '60s',
    },
  },
  thresholds: {
    orders_created_201: ['count==20'],
    orders_conflict_409: ['count==180'],
    orders_error_5xx: ['count==0'],
    checks: ['rate==1'],
  },
};

export function setup() {
  const runId = Date.now();
  const jsonHeaders = { 'Content-Type': 'application/json' };

  // 1. Register STORE_OWNER
  const ownerRes = http.post(
    `${BASE_URL}/api/v1/auth/register`,
    JSON.stringify({
      email: `flash-owner-${runId}@clearplate.io`,
      password: 'LoadTestPassword123!',
      fullName: 'Flash Benchmark Owner',
      role: 'STORE_OWNER',
    }),
    { headers: jsonHeaders }
  );
  if (ownerRes.status !== 201) {
    fail(`Failed to register STORE_OWNER: status=${ownerRes.status} body=${ownerRes.body}`);
  }
  const ownerToken = ownerRes.json('accessToken');
  const ownerAuthHeaders = {
    'Content-Type': 'application/json',
    Authorization: `Bearer ${ownerToken}`,
  };

  // 2. Create Store
  const storeRes = http.post(
    `${BASE_URL}/api/v1/stores`,
    JSON.stringify({
      name: `Flash Sale Store ${runId}`,
      address: '100 Indiranagar, Bengaluru',
      latitude: 12.9716,
      longitude: 77.5946,
      closingTime: '23:00:00',
    }),
    { headers: ownerAuthHeaders }
  );
  if (storeRes.status !== 201) {
    fail(`Failed to create store: status=${storeRes.status} body=${storeRes.body}`);
  }
  const storeId = storeRes.json('id');

  // 3. Create hot listing with totalQty = 20
  const nowMs = Date.now();
  const listingRes = http.post(
    `${BASE_URL}/api/v1/stores/${storeId}/listings`,
    JSON.stringify({
      itemName: 'Flash Sale Gourmet Box',
      description: 'Hot clearance drop - 20 units only',
      originalPriceCents: 1500,
      clearancePriceCents: 600,
      totalQty: 20,
      pickupStart: new Date(nowMs - 60 * 60 * 1000).toISOString(),
      pickupEnd: new Date(nowMs + 4 * 60 * 60 * 1000).toISOString(),
    }),
    { headers: ownerAuthHeaders }
  );
  if (listingRes.status !== 201) {
    fail(`Failed to create listing: status=${listingRes.status} body=${listingRes.body}`);
  }
  const listingId = listingRes.json('id');

  // 4. Register 50 CUSTOMER accounts
  const customerTokens = [];
  for (let i = 0; i < 50; i++) {
    const custRes = http.post(
      `${BASE_URL}/api/v1/auth/register`,
      JSON.stringify({
        email: `flash-cust-${runId}-${i}@clearplate.io`,
        password: 'LoadTestPassword123!',
        fullName: `Flash Customer ${i}`,
        role: 'CUSTOMER',
      }),
      { headers: jsonHeaders }
    );
    if (custRes.status !== 201) {
      fail(`Failed to register customer ${i}: status=${custRes.status} body=${custRes.body}`);
    }
    customerTokens.push(custRes.json('accessToken'));
  }

  return { runId, storeId, listingId, customerTokens };
}

export default function (data) {
  const iter = exec.scenario.iterationInTest;
  const token = data.customerTokens[iter % data.customerTokens.length];
  const idempotencyKey = `flash-${data.runId}-iter-${iter}`;

  const res = http.post(
    `${BASE_URL}/api/v1/orders`,
    JSON.stringify({
      items: [{ listingId: data.listingId, quantity: 1 }],
    }),
    {
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${token}`,
        'Idempotency-Key': idempotencyKey,
      },
    }
  );

  if (res.status === 201) {
    ordersCreated201.add(1);
  } else if (res.status === 409) {
    ordersConflict409.add(1);
  } else {
    ordersError5xx.add(1);
  }

  check(res, {
    'status is 201 or 409': (r) => r.status === 201 || r.status === 409,
  });
}

export function teardown(data) {
  const res = http.get(`${BASE_URL}/api/v1/stores/${data.storeId}/listings`);
  const listings = res.json();
  const activeMatch = Array.isArray(listings)
    ? listings.find((item) => item.id === data.listingId)
    : null;
  const remainingAvailableQty = activeMatch ? activeMatch.availableQty : 0;

  const ok = check(res, {
    'teardown store listings status 200': (r) => r.status === 200,
    'listing availableQty is 0 (sold out)': () => remainingAvailableQty === 0,
  });

  if (!ok) {
    fail(`Teardown verification failed: remainingAvailableQty=${remainingAvailableQty}`);
  }
}
