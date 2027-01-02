import assert from 'node:assert/strict';
import { once } from 'node:events';
import { createServer } from 'node:http';
import { test } from 'node:test';
import { PaymentUnavailable, sign, SimulatedGateway } from '../src/payments.js';

test('the signature matches the one the ESB\'s tests expect', () => {
  assert.equal(sign('{"id":"p1"}', 'secret', 1798800000), 't=1798800000,v1=f4e12b1c4843084be0f7c4af3eb19e808fde2a7d24d15f7b80d8ec2bc7fbebad');
});

test('a payment is reported to the webhook, and a refusal is not a payment', async () => {
  let answer = 200;
  let received;
  const esb = createServer(async (req, res) => {
    received = { signature: req.headers['x-payment-signature'], body: (await req.toArray()).join('') };
    res.writeHead(answer).end();
  }).listen(0);
  await once(esb, 'listening');
  const gateway = new SimulatedGateway({ webhookUrl: `http://localhost:${esb.address().port}`, secret: 'secret' });
  const order = { orderId: 'O1', totalAmount: 100, currency: 'LKR' };

  await gateway.charge(order);
  const { id, ...event } = JSON.parse(received.body);
  assert.ok(id);
  assert.deepEqual(event, { type: 'payment.succeeded', orderId: 'O1', amount: 100, currency: 'LKR' });
  assert.equal(received.signature, sign(received.body, 'secret', received.signature.match(/t=(\d+)/)[1]));

  answer = 503;
  await assert.rejects(gateway.charge(order), PaymentUnavailable);
  esb.close();
  await once(esb, 'close');
  await assert.rejects(gateway.charge(order), PaymentUnavailable);
});
