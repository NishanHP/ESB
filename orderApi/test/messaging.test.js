import assert from 'node:assert/strict';
import { test } from 'node:test';
import { handlePaymentMessage, handleStatusMessage, OrderSender } from '../src/messaging.js';

const STATUS = { eventId: 'e1', orderId: 'O1', status: 'PLACED', occurredAt: '2027-01-01T10:00:00Z' };

test('orders and cancellations stay waiting while Kafka is down and are sent once it is back', async () => {
  const waiting = [{ orderId: 'O1' }, { orderId: 'O2' }];
  const cancelled = ['O1'];
  const sent = [];
  let down = true;
  const store = {
    findUnsent: async () => [...waiting],
    findUnsentCancellations: async () => [...cancelled],
    markCancellationSent: async () => { cancelled.pop(); },
    markSent: async (orderId) => { waiting.splice(waiting.findIndex((order) => order.orderId === orderId), 1); },
  };
  const producer = {
    send: async ({ topic, messages: [message] }) => {
      if (down) {
        throw new Error('no broker');
      }
      sent.push([topic, message.key, JSON.parse(message.value).payload.orderId]);
    },
  };
  const sender = new OrderSender(store, producer, { orders: 'new-order', cancellations: 'order-cancellations' });

  await sender.sendWaiting();
  assert.equal(waiting.length, 2);

  down = false;
  await Promise.all([sender.sendWaiting(), sender.sendWaiting()]); // at the same time, but sent once
  assert.deepEqual(sent, [['new-order', 'O1', 'O1'], ['new-order', 'O2', 'O2'], ['order-cancellations', 'O1', 'O1']]);
  assert.equal(waiting.length, 0);
});

test('a status change is stored', async () => {
  const added = [];
  await handleStatusMessage({ addStatus: async (event) => added.push(event) }, JSON.stringify({ payload: STATUS }));
  assert.deepEqual(added, [STATUS]);
});

test('unreadable status messages are skipped, so they can\'t block the rest', async () => {
  const store = { addStatus: () => assert.fail('was stored') };
  for (const value of ['not json', 'null', '{}', JSON.stringify({ payload: { ...STATUS, occurredAt: 'soon' } })]) {
    await handleStatusMessage(store, value);
  }
});

test('a database problem is thrown, so Kafka delivers the message again', async () => {
  const store = { addStatus: async () => { throw new Error('no database'); } };
  await assert.rejects(handleStatusMessage(store, JSON.stringify({ payload: STATUS })), /no database/);
});

test('a payment sends the order only if the amount is right and it was not cancelled', async () => {
  let sends = 0;
  const sender = { sendWaiting: () => { sends += 1; } };
  const store = { markPaid: async ({ amount, orderId }) => (amount === 100 ? { wasCancelled: orderId === 'CANCELLED' } : null) };
  const pay = (change) => handlePaymentMessage(store, sender, JSON.stringify({
    payload: { eventId: 'p1', type: 'payment.succeeded', orderId: 'O1', amount: 100, currency: 'LKR', ...change },
  }));

  await pay({ amount: 1 });
  await pay({ type: 'payment.failed' });
  await pay({ amount: '100' });
  await pay({ orderId: 'CANCELLED' });
  assert.equal(sends, 0);
  await pay({});
  assert.equal(sends, 1);
});
