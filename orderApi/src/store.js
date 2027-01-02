const SCHEMA = `
  CREATE TABLE IF NOT EXISTS orders (
    order_id    text PRIMARY KEY,
    customer_id text NOT NULL,
    details     jsonb NOT NULL,
    created_at  timestamptz NOT NULL,
    sent_at     timestamptz -- when Kafka got it
  );
  ALTER TABLE orders ADD COLUMN IF NOT EXISTS paid_at timestamptz;
  ALTER TABLE orders ADD COLUMN IF NOT EXISTS cancel_requested_at timestamptz;
  ALTER TABLE orders ADD COLUMN IF NOT EXISTS cancel_sent_at timestamptz; -- when Kafka got the request
  ALTER TABLE orders ADD COLUMN IF NOT EXISTS cancelled_at timestamptz; -- only if cancelled before it was paid
  CREATE INDEX IF NOT EXISTS orders_by_customer ON orders (customer_id, created_at DESC);
  CREATE INDEX IF NOT EXISTS orders_to_send ON orders (created_at) WHERE sent_at IS NULL;
  CREATE INDEX IF NOT EXISTS cancellations_to_send ON orders (cancel_requested_at)
    WHERE cancel_requested_at IS NOT NULL AND cancel_sent_at IS NULL;
  CREATE TABLE IF NOT EXISTS order_status (
    event_id    text PRIMARY KEY, -- the same event can arrive twice
    order_id    text NOT NULL REFERENCES orders,
    status      text NOT NULL,
    occurred_at timestamptz NOT NULL
  );
  CREATE INDEX IF NOT EXISTS order_status_by_order ON order_status (order_id, occurred_at DESC);
`;

// Until an order goes to the ESB, its status isn't stored as an event. It follows from the times in the order itself.
const ORDER_WITH_STATUS = `
  SELECT o.order_id, o.details, o.created_at, o.paid_at, o.cancel_requested_at, o.cancelled_at,
         COALESCE(s.status, CASE WHEN o.cancelled_at IS NOT NULL THEN 'CANCELLED'
                                 WHEN o.paid_at IS NOT NULL THEN 'PAID'
                                 ELSE 'AWAITING_PAYMENT' END) AS status,
         COALESCE(s.occurred_at, o.cancelled_at, o.paid_at, o.created_at) AS status_since
  FROM orders o
  LEFT JOIN LATERAL (
    SELECT status, occurred_at FROM order_status WHERE order_id = o.order_id ORDER BY occurred_at DESC LIMIT 1
  ) s ON true
`;

export class OrderStore {
  constructor(pool) {
    this.pool = pool;
  }

  async prepare() {
    await this.pool.query(SCHEMA);
  }

  async ping() {
    await this.pool.query('SELECT 1');
  }

  async add(order) {
    await this.pool.query(
      'INSERT INTO orders (order_id, customer_id, details, created_at) VALUES ($1, $2, $3, $4)',
      [order.orderId, order.customerId, order, order.orderDate]);
  }

  /** Returns paid orders that Kafka doesn't have yet. */
  async findUnsent() {
    const { rows } = await this.pool.query(
      `SELECT details FROM orders WHERE sent_at IS NULL AND paid_at IS NOT NULL AND cancelled_at IS NULL
       ORDER BY paid_at LIMIT 100`);
    return rows.map((row) => row.details);
  }

  async markSent(orderId) {
    await this.pool.query('UPDATE orders SET sent_at = now() WHERE order_id = $1', [orderId]);
  }

  /**
   * Stores that the customer wants to cancel. An order that isn't paid is cancelled right here, because the ESB
   * doesn't know it. One statement decides, so a payment that arrives at the same moment can't slip in between.
   */
  async requestCancellation(orderId) {
    await this.pool.query(
      `UPDATE orders SET cancel_requested_at = now(), cancelled_at = CASE WHEN paid_at IS NULL THEN now() END
       WHERE order_id = $1 AND cancel_requested_at IS NULL`, [orderId]);
  }

  /** Returns the cancellations that Kafka doesn't have yet. The order itself must have been sent first. */
  async findUnsentCancellations() {
    const { rows } = await this.pool.query(
      `SELECT order_id FROM orders WHERE cancel_requested_at IS NOT NULL AND cancel_sent_at IS NULL
         AND cancelled_at IS NULL AND sent_at IS NOT NULL
       ORDER BY cancel_requested_at LIMIT 100`);
    return rows.map((row) => row.order_id);
  }

  async markCancellationSent(orderId) {
    await this.pool.query('UPDATE orders SET cancel_sent_at = now() WHERE order_id = $1', [orderId]);
  }

  /**
   * Returns null if the order doesn't exist or the amount is wrong, and otherwise whether it was cancelled before
   * the payment arrived. Paying it again changes nothing.
   */
  async markPaid({ orderId, amount, currency }) {
    const { rows } = await this.pool.query(
      `UPDATE orders SET paid_at = COALESCE(paid_at, now())
       WHERE order_id = $1 AND (details->>'totalAmount')::numeric = $2::numeric AND details->>'currency' = $3
       RETURNING cancelled_at`,
      [orderId, amount, currency]);
    return rows.length === 0 ? null : { wasCancelled: rows[0].cancelled_at !== null };
  }

  /** Repeated events, and events for orders placed elsewhere, are ignored. */
  async addStatus({ eventId, orderId, status, occurredAt }) {
    await this.pool.query(
      `INSERT INTO order_status (event_id, order_id, status, occurred_at)
       SELECT $1, order_id, $3, $4 FROM orders WHERE order_id = $2
       ON CONFLICT (event_id) DO NOTHING`,
      [eventId, orderId, status, occurredAt]);
  }

  /** Returns the customer's 50 newest orders. */
  async list(customerId) {
    const { rows } = await this.pool.query(
      `${ORDER_WITH_STATUS} WHERE o.customer_id = $1 ORDER BY o.created_at DESC LIMIT 50`, [customerId]);
    return rows.map(toOrder);
  }

  /** Returns null if the order doesn't exist or belongs to someone else. */
  async find(orderId, customerId) {
    const { rows } = await this.pool.query(
      `${ORDER_WITH_STATUS} WHERE o.order_id = $1 AND o.customer_id = $2`, [orderId, customerId]);
    if (rows.length === 0) {
      return null;
    }
    const history = await this.pool.query(
      'SELECT status, occurred_at FROM order_status WHERE order_id = $1 ORDER BY occurred_at', [orderId]);
    const { created_at, paid_at, cancelled_at } = rows[0];
    return {
      ...toOrder(rows[0]),
      history: [
        { status: 'AWAITING_PAYMENT', at: created_at },
        ...(paid_at ? [{ status: 'PAID', at: paid_at }] : []),
        ...(cancelled_at ? [{ status: 'CANCELLED', at: cancelled_at }] : []),
        ...history.rows.map((row) => ({ status: row.status, at: row.occurred_at })),
      ],
    };
  }
}

function toOrder({ order_id, details, created_at, paid_at, cancel_requested_at, status, status_since }) {
  const { recipient, deliveryAddress, items, totalAmount, currency } = details;
  return {
    orderId: order_id, status, statusSince: status_since, createdAt: created_at,
    paidAt: paid_at, cancelRequestedAt: cancel_requested_at,
    recipient, deliveryAddress, items, totalAmount, currency,
  };
}
