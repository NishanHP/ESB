import { randomUUID } from 'node:crypto';

/**
 * Sends stored orders and cancellations to the ESB. They are saved before they are sent, so a Kafka outage only
 * delays them. One can be sent twice after a crash. The ESB skips repeats.
 */
export class OrderSender {
  #running = null;

  /** @param topics the names of the topics for orders and cancellations */
  constructor(store, producer, topics) {
    this.store = store;
    this.producer = producer;
    this.topics = topics;
  }

  /** Sends everything that is waiting. Calls made while it is busy share the same run. */
  sendWaiting() {
    this.#running ??= this.#send().finally(() => {
      this.#running = null;
    });
    return this.#running;
  }

  async #send() {
    try {
      for (const order of await this.store.findUnsent()) {
        await this.#publish(this.topics.orders, 'NEW_ORDER', order);
        await this.store.markSent(order.orderId);
        console.log(`Sent order ${order.orderId} to the ESB`);
      }
      for (const orderId of await this.store.findUnsentCancellations()) {
        await this.#publish(this.topics.cancellations, 'CANCEL_ORDER', { orderId });
        await this.store.markCancellationSent(orderId);
        console.log(`Asked the ESB to cancel order ${orderId}`);
      }
    } catch (error) {
      console.error('Could not send everything to the ESB, trying again soon:', error.message);
    }
  }

  #publish(topic, messageType, payload) {
    return this.producer.send({
      topic, messages: [{ key: payload.orderId, value: JSON.stringify(toMessage(messageType, payload)) }],
    });
  }
}

function toMessage(messageType, payload) {
  return {
    messageId: randomUUID(),
    correlationId: payload.orderId,
    messageType,
    source: 'ORDER_API',
    destination: 'ESB',
    timestamp: new Date().toISOString(),
    payload,
  };
}

// The handlers below throw if they can't store something, so Kafka delivers the message again.
// Unreadable messages are skipped, so they can't block the rest.

/** Stores a status change that the ESB published. */
export async function handleStatusMessage(store, value) {
  const event = readPayload(value, ({ eventId, orderId, status, occurredAt }) =>
    eventId && orderId && status && !Number.isNaN(Date.parse(occurredAt)));
  if (event) {
    await store.addStatus(event);
  }
}

/** Marks an order as paid, once the payment gateway's message has come through the ESB, and sends it. */
export async function handlePaymentMessage(store, sender, value) {
  const payment = readPayload(value, ({ orderId, type, amount, currency }) =>
    orderId && type && Number.isFinite(amount) && currency);
  if (!payment) {
    return;
  }
  if (payment.type !== 'payment.succeeded') {
    console.log(`Payment for order ${payment.orderId}: ${payment.type}`);
    return;
  }
  const paid = await store.markPaid(payment);
  // Someone has to look at the first two, because money has moved
  if (!paid) {
    console.error(`Payment of ${payment.amount} ${payment.currency} does not match order ${payment.orderId}`);
  } else if (paid.wasCancelled) {
    console.error(`Order ${payment.orderId} was paid after it was cancelled, so it needs a refund`);
  } else {
    sender.sendWaiting();
  }
}

function readPayload(value, isValid) {
  try {
    const { payload } = JSON.parse(value);
    if (!isValid(payload)) {
      throw new Error('a field is missing or invalid');
    }
    return payload;
  } catch (error) {
    console.error('Skipping an unreadable message:', error.message);
    return null;
  }
}
