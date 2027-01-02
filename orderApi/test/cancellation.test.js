import assert from 'node:assert/strict';
import { test } from 'node:test';
import { cancellationOf } from '../src/cancellation.js';

const paidAt = new Date('2027-01-01T10:00:00Z');
const inTime = new Date('2027-01-03T09:59:59Z');
const tooLate = new Date('2027-01-03T10:00:00Z');
const canCancel = (order, now) => cancellationOf({ paidAt, ...order }, now).canCancel;

test('a paid order can be cancelled for 2 days, if it is not packed', () => {
  for (const status of ['PAID', 'PLACED']) {
    assert.equal(canCancel({ status }, inTime), true, status);
    assert.equal(canCancel({ status }, tooLate), false, status);
  }
  for (const status of ['PACKED', 'ON_HOLD', 'DELIVERY_PLANNED', 'CANCELLED', 'REJECTED', 'ADDED_LATER']) {
    assert.equal(canCancel({ status }, paidAt), false, status);
  }
  assert.deepEqual(cancellationOf({ status: 'PAID', paidAt }, paidAt).cancelUntil, tooLate);
});

test('an unpaid order can be cancelled at any time, but only once', () => {
  assert.equal(canCancel({ status: 'AWAITING_PAYMENT', paidAt: null }, tooLate), true);
  assert.equal(canCancel({ status: 'PLACED', cancelRequestedAt: paidAt }, paidAt), false);
});
