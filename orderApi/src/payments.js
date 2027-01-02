import { createHmac, randomUUID } from 'node:crypto';

export class PaymentUnavailable extends Error {}

/**
 * Stands in for a payment gateway. Every payment succeeds, and no card is involved.
 * Like a real gateway, it reports the payment to the ESB's webhook with a signature.
 *
 * To use a real gateway, write a class with the same charge method that starts a payment there,
 * and let the gateway call the webhook.
 */
export class SimulatedGateway {
  constructor({ webhookUrl, secret }) {
    this.webhookUrl = webhookUrl;
    this.secret = secret;
  }

  async charge({ orderId, totalAmount, currency }) {
    const body = JSON.stringify({
      id: `pay_${randomUUID()}`, type: 'payment.succeeded', orderId, amount: totalAmount, currency,
    });
    let response;
    try {
      response = await fetch(this.webhookUrl, {
        method: 'POST',
        headers: { 'content-type': 'application/json', 'x-payment-signature': sign(body, this.secret) },
        body,
        signal: AbortSignal.timeout(8000),
      });
    } catch (cause) {
      throw new PaymentUnavailable('The ESB can not be reached', { cause });
    }
    if (!response.ok) {
      throw new PaymentUnavailable(`The ESB answered ${response.status}`);
    }
  }
}

/** The time is signed too, so a recorded message can't be sent again later. */
export function sign(body, secret, seconds = Math.floor(Date.now() / 1000)) {
  const signature = createHmac('sha256', secret).update(`${seconds}.${body}`).digest('hex');
  return `t=${seconds},v1=${signature}`;
}
