import http from 'k6/http';
import { check, fail } from 'k6';
import { Rate, Trend } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';

const nearbyLatency = new Trend('nearby_req_duration', true);
const nearbyErrorRate = new Rate('nearby_non_200_rate');

export const options = {
  setupTimeout: '60s',
  vus: 50,
  duration: '20s',
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(90)', 'p(95)', 'p(99)'],
  thresholds: {
    nearby_non_200_rate: ['rate==0'],
    checks: ['rate==1'],
  },
};

export function setup() {
  const runId = Date.now();
  const jsonHeaders = { 'Content-Type': 'application/json' };

  const ownerRes = http.post(
    `${BASE_URL}/api/v1/auth/register`,
    JSON.stringify({
      email: `nearby-owner-${runId}@clearplate.io`,
      password: 'LoadTestPassword123!',
      fullName: 'Nearby Benchmark Owner',
      role: 'STORE_OWNER',
    }),
    { headers: jsonHeaders }
  );

  if (ownerRes.status !== 201) {
    fail(`Failed to register STORE_OWNER in setup: status=${ownerRes.status} body=${ownerRes.body}`);
  }

  const ownerToken = ownerRes.json('accessToken');
  const authHeaders = {
    'Content-Type': 'application/json',
    Authorization: `Bearer ${ownerToken}`,
  };

  // Create 5 stores within 3 km of (12.9716, 77.5946)
  const storeCoords = [
    { lat: 12.9736, lng: 77.5946 },
    { lat: 12.9716, lng: 77.5986 },
    { lat: 12.9686, lng: 77.5926 },
    { lat: 12.9766, lng: 77.5996 },
    { lat: 12.9656, lng: 77.6016 },
  ];

  const storeIds = [];
  for (let i = 0; i < storeCoords.length; i++) {
    const storeRes = http.post(
      `${BASE_URL}/api/v1/stores`,
      JSON.stringify({
        name: `Benchmark Store ${runId}-${i + 1}`,
        address: `${100 + i} MG Road, Bengaluru`,
        latitude: storeCoords[i].lat,
        longitude: storeCoords[i].lng,
        closingTime: '23:00:00',
      }),
      { headers: authHeaders }
    );
    if (storeRes.status !== 201) {
      fail(`Failed to create store ${i}: status=${storeRes.status} body=${storeRes.body}`);
    }
    storeIds.push(storeRes.json('id'));
  }

  // Publish 50 active clearance listings (10 per store)
  const nowMs = Date.now();
  const pickupStart = new Date(nowMs - 60 * 60 * 1000).toISOString();
  const pickupEnd = new Date(nowMs + 4 * 60 * 60 * 1000).toISOString();

  for (let i = 0; i < 50; i++) {
    const storeId = storeIds[i % storeIds.length];
    const listingRes = http.post(
      `${BASE_URL}/api/v1/stores/${storeId}/listings`,
      JSON.stringify({
        itemName: `Clearance Meal #${i + 1}`,
        description: 'End-of-day surplus meal box',
        originalPriceCents: 1200,
        clearancePriceCents: 500 + (i % 5) * 50,
        totalQty: 25,
        pickupStart,
        pickupEnd,
      }),
      { headers: authHeaders }
    );
    if (listingRes.status !== 201) {
      fail(`Failed to create listing ${i}: status=${listingRes.status} body=${listingRes.body}`);
    }
  }

  return { storeIds };
}

export default function () {
  const res = http.get(
    `${BASE_URL}/api/v1/listings/nearby?lat=12.9716&lng=77.5946&radiusKm=5&page=0&size=20`
  );

  nearbyLatency.add(res.timings.duration);
  nearbyErrorRate.add(res.status !== 200);

  check(res, {
    'status is 200': (r) => r.status === 200,
    'returns content array': (r) => r.status === 200 && Array.isArray(r.json('content')),
  });
}
