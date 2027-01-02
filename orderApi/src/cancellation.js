const DAYS = 2;
const WINDOW_MS = DAYS * 24 * 60 * 60 * 1000;
const NOT_PACKED = ['PAID', 'PLACED'];

/**
 * Tells whether the customer may cancel an order, and why not. An unpaid order can always be cancelled.
 * A paid one only for 2 days, and never once it is packed. The warehouse has the last word on that,
 * because it may have packed the order a moment ago.
 */
export function cancellationOf({ status, paidAt, cancelRequestedAt }, now = new Date()) {
  if (cancelRequestedAt) {
    return { canCancel: false, reason: 'The cancellation is already requested' };
  }
  if (status === 'AWAITING_PAYMENT') {
    return { canCancel: true };
  }
  if (status === 'CANCELLED' || status === 'REJECTED') {
    return { canCancel: false, reason: 'This order was not placed, so there is nothing to cancel' };
  }
  if (!NOT_PACKED.includes(status)) {
    return { canCancel: false, reason: "This order is already packed, so it can't be cancelled" };
  }
  const cancelUntil = new Date(paidAt.getTime() + WINDOW_MS);
  return now < cancelUntil
    ? { canCancel: true, cancelUntil }
    : { canCancel: false, reason: `An order can be cancelled for ${DAYS} days after paying` };
}
