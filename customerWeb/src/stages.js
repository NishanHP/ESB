// What happens to an order, in order. An order keeps to this unless something goes wrong.
const STAGES = [
  { status: 'AWAITING_PAYMENT', title: 'Order created' },
  { status: 'PAID', title: 'Paid' },
  { status: 'PLACED', title: 'At the warehouse' },
  { status: 'PACKED', title: 'Packed' },
  { status: 'DELIVERY_PLANNED', title: 'Delivery planned' },
];
const FINAL = new Set(['DELIVERY_PLANNED', 'CANCELLED', 'REJECTED']);
const FAILED = new Set(['CANCELLED', 'REJECTED']);

const TITLES = {
  AWAITING_PAYMENT: 'Waiting for payment',
  PAID: 'Paid',
  PLACED: 'At the warehouse',
  PACKED: 'Packed',
  ON_HOLD: 'On hold',
  DELIVERY_PLANNED: 'Delivery planned',
  CANCELLED: 'Not placed',
  REJECTED: 'Not placed',
};

/** Takes an order, because a cancelled one reads differently if the customer asked for it. */
export function statusTitle({ status, cancelRequestedAt }) {
  if (status === 'CANCELLED' && cancelRequestedAt) {
    return 'Cancelled';
  }
  return isCancelling({ status, cancelRequestedAt }) ? 'Cancelling' : TITLES[status] ?? 'In progress';
}

/** The customer asked to cancel, and the warehouse hasn't answered yet. */
export const isCancelling = ({ status, cancelRequestedAt }) =>
  Boolean(cancelRequestedAt) && (status === 'PAID' || status === 'PLACED');

export const isFinal = (status) => FINAL.has(status);
export const hasFailed = (status) => FAILED.has(status);

/** Lists the stages with the time each was reached. A failed order shows only what really happened. */
export function stagesOf(order) {
  const { status, history } = order;
  const reachedAt = (stage) => history.findLast((entry) => entry.status === stage)?.at ?? null;
  const stages = STAGES.map((stage) => ({ ...stage, at: reachedAt(stage.status) }));
  if (hasFailed(status)) {
    return [...stages.filter((stage) => stage.at), { status, title: statusTitle(order), at: reachedAt(status) }];
  }
  return stages;
}
