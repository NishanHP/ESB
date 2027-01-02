import { Kafka, logLevel, Partitioners } from 'kafkajs';
import pg from 'pg';
import { createApp } from './app.js';
import { requireCustomer } from './auth.js';
import { handlePaymentMessage, handleStatusMessage, OrderSender } from './messaging.js';
import { SimulatedGateway } from './payments.js';
import { OrderStore } from './store.js';

const {
  PORT = '3001',
  DATABASE_URL = 'postgresql://orders:orders@localhost:5345/orders',
  KAFKA_BROKERS = 'localhost:9092',
  OIDC_ISSUER = 'http://localhost:8180/realms/swiftlogistics',
  PAYMENT_WEBHOOK_URL = 'http://localhost:8080/webhooks/payments',
  PAYMENT_WEBHOOK_SECRET = 'payment-local-secret', // for local development only
  OIDC_JWKS_URL = `${OIDC_ISSUER}/protocol/openid-connect/certs`,
} = process.env;
const NEW_ORDER_TOPIC = 'new-order';
const CANCELLATIONS_TOPIC = 'order-cancellations';
const ORDER_STATUS_TOPIC = 'order-status';
const PAYMENTS_TOPIC = 'payment-events';
const RESEND_MS = 5000;

const pool = new pg.Pool({ connectionString: DATABASE_URL });
pool.on('error', (error) => console.error('Lost a database connection:', error.message));
const store = new OrderStore(pool);
await store.prepare();

const kafka = new Kafka({ clientId: 'order-api', brokers: KAFKA_BROKERS.split(','), logLevel: logLevel.WARN });
const admin = kafka.admin();
await admin.connect();
// Does nothing for topics that exist. The ESB may not have started yet.
await admin.createTopics({
  topics: [NEW_ORDER_TOPIC, CANCELLATIONS_TOPIC, ORDER_STATUS_TOPIC, PAYMENTS_TOPIC]
    .map((topic) => ({ topic, numPartitions: 1, replicationFactor: 1 })),
});
await admin.disconnect();

const producer = kafka.producer({ createPartitioner: Partitioners.DefaultPartitioner });
await producer.connect();
const sender = new OrderSender(store, producer, { orders: NEW_ORDER_TOPIC, cancellations: CANCELLATIONS_TOPIC });
const resend = setInterval(() => sender.sendWaiting(), RESEND_MS);

const consumer = kafka.consumer({ groupId: 'order-api' });
consumer.on(consumer.events.CRASH, ({ payload }) => {
  if (!payload.restart) {
    console.error('The Kafka consumer stopped for good:', payload.error);
    process.exit(1); // Docker starts it again
  }
});
await consumer.connect();
await consumer.subscribe({ topics: [ORDER_STATUS_TOPIC, PAYMENTS_TOPIC], fromBeginning: true });
await consumer.run({
  eachMessage: ({ topic, message }) => (topic === PAYMENTS_TOPIC
    ? handlePaymentMessage(store, sender, message.value)
    : handleStatusMessage(store, message.value)),
});

const app = createApp({
  store,
  sender,
  payments: new SimulatedGateway({ webhookUrl: PAYMENT_WEBHOOK_URL, secret: PAYMENT_WEBHOOK_SECRET }),
  requireCustomer: requireCustomer({ issuer: OIDC_ISSUER, jwksUrl: OIDC_JWKS_URL }),
});
const server = app.listen(Number(PORT), () => console.log(`Order API on port ${PORT}`));

for (const signal of ['SIGINT', 'SIGTERM']) {
  process.once(signal, async () => {
    console.log('Shutting down');
    clearInterval(resend);
    await new Promise((resolve) => server.close(resolve));
    await Promise.allSettled([consumer.disconnect(), producer.disconnect()]);
    await pool.end();
    process.exit(0);
  });
}
