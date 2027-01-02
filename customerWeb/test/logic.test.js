import { describe, expect, test } from 'vitest';
import { code39 } from '../src/barcode.js';
import { cartLines, cartTotal, setQuantity } from '../src/cart.js';
import { isFinal, stagesOf, statusTitle } from '../src/stages.js';

describe('cart', () => {
  test('keeps quantities between 1 and 100, and zero takes an item out', () => {
    expect(setQuantity({}, 'A', 2)).toEqual({ A: 2 });
    expect(setQuantity({ A: 2, B: 1 }, 'A', 0)).toEqual({ B: 1 });
    expect(setQuantity({ A: 2 }, 'A', -1)).toEqual({});
    expect(setQuantity({}, 'A', 1000)).toEqual({ A: 100 });
  });

  test('adds up exactly and ignores products that are gone', () => {
    const lines = cartLines({ A: 3, GONE: 1 }, [{ itemId: 'A', unitPrice: 0.1 }, { itemId: 'B', unitPrice: 5 }]);
    expect(lines).toEqual([{ itemId: 'A', unitPrice: 0.1, quantity: 3 }]);
    expect(cartTotal(lines)).toBe(0.3);
  });
});

describe('stages', () => {
  const at = '2027-01-01T10:00:00Z';
  const history = (...statuses) => statuses.map((status) => ({ status, at }));
  const reached = (order) => stagesOf(order).filter((stage) => stage.at).map((stage) => stage.status);

  test('show what is done and what comes next', () => {
    const order = { status: 'PLACED', history: history('AWAITING_PAYMENT', 'PAID', 'PLACED') };
    expect(reached(order)).toEqual(['AWAITING_PAYMENT', 'PAID', 'PLACED']);
    expect(stagesOf(order)).toHaveLength(5);
  });

  test('of a failed order end where it failed', () => {
    const order = { status: 'CANCELLED', history: history('AWAITING_PAYMENT', 'PAID', 'CANCELLED') };
    expect(stagesOf(order).map((stage) => stage.status)).toEqual(['AWAITING_PAYMENT', 'PAID', 'CANCELLED']);
  });

  test('a cancellation shows as such until the order is packed', () => {
    const cancelRequestedAt = at;
    expect(statusTitle({ status: 'PLACED', cancelRequestedAt })).toBe('Cancelling');
    expect(statusTitle({ status: 'CANCELLED', cancelRequestedAt })).toBe('Cancelled');
    expect(statusTitle({ status: 'CANCELLED', cancelRequestedAt: null })).toBe('Not placed');
    expect(statusTitle({ status: 'PACKED', cancelRequestedAt })).toBe('Packed');
  });

  test('a status that is added later does not break the page', () => {
    expect(statusTitle({ status: 'SOMETHING_NEW' })).toBe('In progress');
    expect(isFinal('SOMETHING_NEW')).toBe(false);
  });
});

describe('barcode', () => {
  test('has a start, the text and a stop, with five bars each', () => {
    expect(code39('ORD-2A').bars).toHaveLength((6 + 2) * 5);
  });

  test('refuses what Code 39 has no bars for', () => {
    expect(() => code39('é')).toThrow();
  });
});
