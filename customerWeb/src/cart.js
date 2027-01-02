export const MAX_QUANTITY = 100;

/** Changes how many of an item are in the cart. Zero takes it out. The cart maps item IDs to quantities. */
export function setQuantity(cart, itemId, quantity) {
  const { [itemId]: _removed, ...rest } = cart;
  const allowed = Math.min(Math.max(Math.trunc(quantity) || 0, 0), MAX_QUANTITY);
  return allowed === 0 ? rest : { ...cart, [itemId]: allowed };
}

/** Lists what is in the cart with its products. Products that are no longer sold are left out. */
export function cartLines(cart, products) {
  return products.filter(({ itemId }) => cart[itemId]).map((product) => ({ ...product, quantity: cart[product.itemId] }));
}

/** Only for showing. The Order API works out what the customer pays. */
export function cartTotal(lines) {
  return lines.reduce((sum, { unitPrice, quantity }) => sum + Math.round(unitPrice * 100) * quantity, 0) / 100;
}
