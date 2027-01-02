import { randomInt } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { z } from 'zod';

export const CURRENCY = 'LKR';
export const products = JSON.parse(readFileSync(new URL('./products.json', import.meta.url), 'utf8'))
  .map((product) => ({ ...product, currency: CURRENCY }));
const productsById = new Map(products.map((product) => [product.itemId, product]));

const text = z.string().trim().min(1).max(200);

// Prices and customer IDs are not accepted from the browser. Unknown fields are refused, so nobody
// gets the idea that they work.
const newOrder = z.strictObject({
  recipient: z.strictObject({ name: text, phone: text }),
  deliveryAddress: z.strictObject({ street: text, city: text, postalCode: text.optional() }),
  items: z.array(z.strictObject({ itemId: text, quantity: z.int().min(1).max(100) })).min(1).max(50),
});

export class InvalidOrder extends Error {
  constructor(problems) {
    super('The order is not valid');
    this.problems = problems;
  }
}

/** Turns a customer's request into the order that the ESB expects. */
export function createOrder(body, customerId, now = new Date()) {
  const { success, data, error } = newOrder.safeParse(body);
  if (!success) {
    throw new InvalidOrder(error.issues.map(({ path, message }) => `${path.join('.') || 'body'}: ${message}`));
  }
  const unknown = data.items.filter(({ itemId }) => !productsById.has(itemId));
  if (unknown.length > 0) {
    throw new InvalidOrder(unknown.map(({ itemId }) => `items: there is no product ${itemId}`));
  }

  const items = data.items.map(({ itemId, quantity }) => {
    const { name, unitPrice } = productsById.get(itemId);
    return { itemId, name, quantity, unitPrice };
  });
  // Add up in cents, because decimals like 0.1 are not exact
  const cents = items.reduce((sum, item) => sum + Math.round(item.unitPrice * 100) * item.quantity, 0);

  return {
    orderId: newOrderId(),
    customerId,
    orderDate: now.toISOString(),
    recipient: data.recipient,
    deliveryAddress: data.deliveryAddress,
    items,
    totalAmount: cents / 100,
    currency: CURRENCY,
  };
}

// No 0, O, 1 or I, so customers can read it out on the phone
const LETTERS = '23456789ABCDEFGHJKLMNPQRSTUVWXYZ';

function newOrderId() {
  return `ORD-${Array.from({ length: 10 }, () => LETTERS[randomInt(LETTERS.length)]).join('')}`;
}
