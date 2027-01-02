import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { after, before, test } from 'node:test';
import pg from 'pg';
import { createOrder } from '../src/orders.js';
import { OrderStore } from '../src/store.js';

// Needs a real PostgreSQL. CI has one.
const connectionString = process.env.TEST_DATABASE_URL;

test('store', { skip: !connectionString && 'TEST_DATABASE_URL is not set' }, async (t) => {
  const pool = new pg.Pool({ connectionString });
  const store = new OrderStore(pool);
  const customerId = randomUUID();
  const newOrder = () => createOrder({
    recipient: { name: 'Kamal', phone: '077' },
    deliveryAddress: { street: '1 Main St', city: 'Matara' },
    items: [{ itemId: 'MOUSE-1', quantity: 2 }],
  }, customerId);
  const order = newOrder();

  const add = async (added) => {
    await store.add(added);
    return added;
  };

  before(async () => {
    await store.prepare();
    await store.prepare(); // safe on every start
    await store.add(order);
  });
  after(() => pool.end());

  await t.test('a new order is sent only after it is paid in full', async () => {
    const waiting = async () => (await store.findUnsent()).some(({ orderId }) => orderId === order.orderId);
    const found = await store.find(order.orderId, customerId);
    assert.equal(found.status, 'AWAITING_PAYMENT');
    assert.equal(found.totalAmount, 9000);
    assert.ok(!(await waiting()));

    const payment = { orderId: order.orderId, amount: 9000, currency: 'LKR' };
    assert.equal(await store.markPaid({ ...payment, amount: 1 }), null);
    assert.equal(await store.markPaid({ ...payment, currency: 'USD' }), null);
    assert.equal(await store.markPaid({ ...payment, orderId: 'UNKNOWN' }), null);
    assert.ok(!(await waiting()));

    assert.deepEqual(await store.markPaid(payment), { wasCancelled: false });
    const paid = await store.find(order.orderId, customerId);
    assert.deepEqual(await store.markPaid(payment), { wasCancelled: false }); // the gateway can say it twice
    assert.deepEqual(await store.find(order.orderId, customerId), paid);
    assert.deepEqual(paid.history.map(({ status }) => status), ['AWAITING_PAYMENT', 'PAID']);
    assert.ok(await waiting());

    await store.markSent(order.orderId);
    assert.ok(!(await waiting()));
  });

  await t.test('the newest status wins, whatever order the events arrive in', async () => {
    const packed = { eventId: randomUUID(), orderId: order.orderId, status: 'PACKED', occurredAt: '2027-01-01T11:00:00Z' };
    await store.addStatus(packed);
    await store.addStatus(packed); // delivered twice
    await store.addStatus({ ...packed, eventId: randomUUID(), status: 'PLACED', occurredAt: '2027-01-01T10:00:00Z' });

    const found = await store.find(order.orderId, customerId);
    assert.equal(found.status, 'PACKED');
    assert.deepEqual(found.history.map(({ status }) => status), ['AWAITING_PAYMENT', 'PAID', 'PLACED', 'PACKED']);
    assert.equal((await store.list(customerId))[0].status, 'PACKED');
  });

  await t.test('an unpaid order is cancelled at once and never sent, even if a payment still arrives', async () => {
    const { orderId } = await add(newOrder());
    await store.requestCancellation(orderId);
    assert.equal((await store.find(orderId, customerId)).status, 'CANCELLED');

    assert.deepEqual(await store.markPaid({ orderId, amount: 9000, currency: 'LKR' }), { wasCancelled: true });
    const found = await store.find(orderId, customerId);
    assert.equal(found.status, 'CANCELLED');
    assert.ok(found.paidAt); // so the customer is told about the refund
    assert.ok(!(await store.findUnsent()).some((unsent) => unsent.orderId === orderId));
    assert.ok(!(await store.findUnsentCancellations()).includes(orderId));
  });

  await t.test('the cancellation of a paid order is sent once, after the order', async () => {
    const { orderId } = await add(newOrder());
    await store.markPaid({ orderId, amount: 9000, currency: 'LKR' });
    await store.requestCancellation(orderId);
    assert.ok(!(await store.findUnsentCancellations()).includes(orderId));
    await store.markSent(orderId);
    assert.ok((await store.findUnsentCancellations()).includes(orderId));

    const { cancelRequestedAt, status } = await store.find(orderId, customerId);
    assert.equal(status, 'PAID'); // until the ESB says that it worked
    await store.markCancellationSent(orderId);
    await store.requestCancellation(orderId); // asked again
    assert.deepEqual((await store.find(orderId, customerId)).cancelRequestedAt, cancelRequestedAt);
    assert.ok(!(await store.findUnsentCancellations()).includes(orderId));
  });

  await t.test('orders of other customers and unknown orders are not found', async () => {
    assert.equal(await store.find(order.orderId, 'someone-else'), null);
    assert.deepEqual(await store.list('someone-else'), []);
    await store.addStatus({ eventId: randomUUID(), orderId: 'UNKNOWN', status: 'PLACED', occurredAt: '2027-01-01T10:00:00Z' });
  });
});
