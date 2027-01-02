import assert from 'node:assert/strict';
import { once } from 'node:events';
import { createServer } from 'node:http';
import { after, before, beforeEach, test } from 'node:test';
import { exportJWK, generateKeyPair, SignJWT } from 'jose';
import { createApp } from '../src/app.js';
import { requireCustomer } from '../src/auth.js';
import { PaymentUnavailable } from '../src/payments.js';

const ISSUER = 'http://keycloak/realms/swiftlogistics';
const ORDER = {
  recipient: { name: 'Kamal', phone: '0770000000' },
  deliveryAddress: { street: '1 Main St', city: 'Matara' },
  items: [{ itemId: 'LAPTOP-1', quantity: 1 }, { itemId: 'CABLE-1', quantity: 2 }],
};

let keycloak, server, url, keys, stored, charged, cancelled, gatewayDown;

before(async () => {
  keys = await generateKeyPair('RS256');
  const jwk = { ...(await exportJWK(keys.publicKey)), kid: 'k1', alg: 'RS256' };
  keycloak = createServer((req, res) => res.end(JSON.stringify({ keys: [jwk] }))).listen(0);
  await once(keycloak, 'listening');

  const store = {
    ping: async () => {},
    add: async (order) => { stored.push({ ...order, status: 'AWAITING_PAYMENT' }); },
    requestCancellation: async (orderId) => { cancelled.push(orderId); },
    list: async (customerId) => stored.filter((order) => order.customerId === customerId),
    find: async (orderId, customerId) =>
      stored.find((order) => order.orderId === orderId && order.customerId === customerId) ?? null,
  };
  server = createApp({
    store,
    sender: { sendWaiting: () => {} },
    payments: {
      charge: async (order) => {
        if (gatewayDown) {
          throw new PaymentUnavailable('down');
        }
        charged.push(order.orderId);
      },
    },
    requireCustomer: requireCustomer({ issuer: ISSUER, jwksUrl: `http://localhost:${keycloak.address().port}` }),
  }).listen(0);
  await once(server, 'listening');
  url = `http://localhost:${server.address().port}`;
});

beforeEach(() => {
  stored = [];
  charged = [];
  cancelled = [];
  gatewayDown = false;
});

after(() => {
  server.close();
  keycloak.close();
});

function token({ sub = 'kamal', audience = 'order-api', issuer = ISSUER, roles = ['customer'], expires = '5m', key = keys.privateKey } = {}) {
  return new SignJWT({ resource_access: { 'order-api': { roles } } })
    .setProtectedHeader({ alg: 'RS256', kid: 'k1' })
    .setSubject(sub).setAudience(audience).setIssuer(issuer).setExpirationTime(expires).sign(key);
}

async function call(path, { login, body } = {}) {
  const response = await fetch(url + path, {
    method: body === undefined ? 'GET' : 'POST',
    headers: { ...(login && { authorization: `Bearer ${login}` }), 'content-type': 'application/json' },
    body: typeof body === 'string' ? body : JSON.stringify(body),
  });
  return { status: response.status, location: response.headers.get('location'), body: await response.json() };
}

test('a customer places an order with our prices and their own ID', async () => {
  const response = await call('/api/orders', { login: await token(), body: ORDER });

  assert.equal(response.status, 201);
  assert.equal(response.body.status, 'AWAITING_PAYMENT');
  assert.equal(response.location, `/api/orders/${response.body.orderId}`);
  assert.equal(stored[0].customerId, 'kamal');
  assert.equal(stored[0].totalAmount, 253000);
  assert.deepEqual(stored[0].items[0], { itemId: 'LAPTOP-1', name: 'Laptop', quantity: 1, unitPrice: 250000 });
  assert.deepEqual(charged, []);
});

test('only the customer can pay, and only once', async () => {
  const login = await token();
  const { orderId } = (await call('/api/orders', { login, body: ORDER })).body;
  const pay = (as) => call(`/api/orders/${orderId}/pay`, { login: as, body: {} });

  assert.equal((await pay(undefined)).status, 401);
  assert.equal((await pay(await token({ sub: 'nimal' }))).status, 404);
  gatewayDown = true;
  assert.equal((await pay(login)).status, 503);
  gatewayDown = false;
  assert.equal((await pay(login)).status, 202);
  stored[0].status = 'PAID';
  assert.equal((await pay(login)).status, 409);
  assert.deepEqual(charged, [orderId]);
});

test('only the customer can cancel, and only until it is packed', async () => {
  const login = await token();
  const { orderId } = (await call('/api/orders', { login, body: ORDER })).body;
  const cancel = (as) => call(`/api/orders/${orderId}/cancel`, { login: as, body: {} });

  assert.equal((await cancel(undefined)).status, 401);
  assert.equal((await cancel(await token({ sub: 'nimal' }))).status, 404);
  Object.assign(stored[0], { status: 'PACKED', paidAt: new Date() });
  const refused = await cancel(login);
  assert.equal(refused.status, 409);
  assert.match(refused.body.error, /already packed/);
  assert.deepEqual(cancelled, []);

  stored[0].status = 'PLACED';
  assert.equal((await call(`/api/orders/${orderId}`, { login })).body.canCancel, true);
  assert.equal((await cancel(login)).status, 202);
  assert.deepEqual(cancelled, [orderId]);
  stored[0].cancelRequestedAt = new Date();
  assert.equal((await cancel(login)).status, 202); // pressed twice
  assert.equal((await call(`/api/orders/${orderId}`, { login })).body.canCancel, false);
});

test('bad orders are refused and not stored', async () => {
  const login = await token();
  const cases = {
    'own price': { ...ORDER, totalAmount: 1 },
    'own item price': { ...ORDER, items: [{ itemId: 'LAPTOP-1', quantity: 1, unitPrice: 1 }] },
    'someone else as the customer': { ...ORDER, customerId: 'nimal' },
    'unknown product': { ...ORDER, items: [{ itemId: 'NOPE', quantity: 1 }] },
    'negative quantity': { ...ORDER, items: [{ itemId: 'LAPTOP-1', quantity: -1 }] },
    'no items': { ...ORDER, items: [] },
    'no phone': { ...ORDER, recipient: { name: 'Kamal' } },
    'broken JSON': '{',
  };
  for (const [name, body] of Object.entries(cases)) {
    assert.equal((await call('/api/orders', { login, body })).status, 400, name);
  }
  assert.equal(stored.length, 0);
});

test('a customer sees only their own orders', async () => {
  const kamal = await token();
  const nimal = await token({ sub: 'nimal' });
  const { orderId } = (await call('/api/orders', { login: kamal, body: ORDER })).body;

  assert.equal((await call('/api/orders', { login: kamal })).body.length, 1);
  assert.equal((await call(`/api/orders/${orderId}`, { login: kamal })).status, 200);
  assert.equal((await call('/api/orders', { login: nimal })).body.length, 0);
  assert.equal((await call(`/api/orders/${orderId}`, { login: nimal })).status, 404);
});

test('only valid customer logins are accepted', async () => {
  const other = await generateKeyPair('RS256');
  const logins = {
    'no login': [undefined, 401],
    garbage: ['abc', 401],
    expired: [await token({ expires: '-1m' }), 401],
    'for another service': [await token({ audience: 'cms' }), 401],
    'from another issuer': [await token({ issuer: 'http://evil' }), 401],
    'signed by someone else': [await token({ key: other.privateKey }), 401],
    'not a customer': [await token({ roles: [] }), 403],
  };
  for (const [name, [login, status]] of Object.entries(logins)) {
    assert.equal((await call('/api/orders', { login })).status, status, name);
  }
});

test('unreachable Keycloak is not the customer\'s fault', async () => {
  const check = requireCustomer({ issuer: ISSUER, jwksUrl: 'http://localhost:1' });
  const login = await token();
  const res = { status(code) { this.code = code; return this; }, json() {}, set() {} };
  await check({ get: () => `Bearer ${login}` }, res, () => assert.fail('was let through'));
  assert.equal(res.code, 503);
});

test('anyone can see the products', async () => {
  const { status, body } = await call('/api/products');
  assert.equal(status, 200);
  assert.ok(body.every((product) => product.unitPrice > 0 && product.weightKg > 0 && product.currency === 'LKR'));
});
