import express from 'express';
import { rateLimit } from 'express-rate-limit';
import { cancellationOf } from './cancellation.js';
import { createOrder, InvalidOrder, products } from './orders.js';
import { PaymentUnavailable } from './payments.js';

export function createApp({ store, sender, payments, requireCustomer }) {
  const app = express();
  app.set('trust proxy', 'loopback, uniquelocal'); // the website's proxy tells the visitor's address
  app.disable('x-powered-by');

  app.get('/health', async (req, res) => {
    await store.ping();
    res.json({ status: 'OK' });
  });

  app.use('/api', rateLimit({ windowMs: 60_000, limit: 120, standardHeaders: 'draft-8', legacyHeaders: false }));
  app.use(express.json({ limit: '100kb' }));

  app.get('/api/products', (req, res) => {
    res.json(products);
  });

  app.post('/api/orders', requireCustomer, async (req, res) => {
    const order = createOrder(req.body, req.customerId);
    await store.add(order);
    res.status(201).location(`/api/orders/${order.orderId}`).json({
      orderId: order.orderId, status: 'AWAITING_PAYMENT', totalAmount: order.totalAmount, currency: order.currency,
    });
  });

  // 202, because the order is paid only once the gateway says so. The status tells how it went.
  app.post('/api/orders/:orderId/pay', requireCustomer, async (req, res) => {
    const order = await store.find(req.params.orderId, req.customerId);
    if (!order) {
      return res.status(404).json({ error: 'There is no such order' });
    }
    if (order.status !== 'AWAITING_PAYMENT') {
      const error = order.cancelRequestedAt ? 'This order was cancelled' : 'This order is already paid';
      return res.status(409).json({ error });
    }
    await payments.charge(order);
    res.status(202).json({ orderId: order.orderId });
  });

  // 202, because the warehouse may have just packed the order. The status tells how it went.
  app.post('/api/orders/:orderId/cancel', requireCustomer, async (req, res) => {
    const order = await store.find(req.params.orderId, req.customerId);
    if (!order) {
      return res.status(404).json({ error: 'There is no such order' });
    }
    const { canCancel, reason } = cancellationOf(order);
    if (!canCancel && !order.cancelRequestedAt) { // asking twice does no harm
      return res.status(409).json({ error: reason });
    }
    await store.requestCancellation(order.orderId);
    sender.sendWaiting();
    res.status(202).json({ orderId: order.orderId });
  });

  app.get('/api/orders', requireCustomer, async (req, res) => {
    res.json(await store.list(req.customerId));
  });

  app.get('/api/orders/:orderId', requireCustomer, async (req, res) => {
    const order = await store.find(req.params.orderId, req.customerId);
    if (!order) {
      // The same answer for someone else's order, so nobody can find out which IDs exist
      return res.status(404).json({ error: 'There is no such order' });
    }
    const { canCancel, cancelUntil } = cancellationOf(order);
    res.json({ ...order, canCancel, cancelUntil });
  });

  app.use((req, res) => {
    res.status(404).json({ error: 'Not found' });
  });

  // Express needs all four parameters to see this as the error handler
  // eslint-disable-next-line no-unused-vars
  app.use((error, req, res, next) => {
    if (error instanceof InvalidOrder) {
      return res.status(400).json({ error: error.message, problems: error.problems });
    }
    if (error instanceof PaymentUnavailable) {
      console.error('Payment failed:', error.cause ?? error.message);
      return res.status(503).json({ error: 'Payment is not available right now. Try again in a moment' });
    }
    if (error.status >= 400 && error.status < 500) {
      return res.status(error.status).json({ error: 'The request could not be read' });
    }
    console.error(error);
    res.status(500).json({ error: 'Something went wrong' });
  });

  return app;
}
