[![CI](https://github.com/NishanHP/ESB/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/NishanHP/ESB/actions/workflows/ci.yml)

This is example ESB application with test servers

## How an order moves

1. **Ordered:** website -> Order API (Node.js), which stores the order and waits for the payment.
2. **Paid:** payment gateway -> signed webhook in the ESB -> `payment-events` -> Order API -> `new-order` -> ESB.
3. **Placed:** ESB -> CMS -> WMS. The ESB then waits, possibly for hours, while the warehouse packs the order.
4. **Ready:** `order-ready` -> ESB -> ROS plans the route.
5. **Status:** at each change, the ESB publishes to `order-status`. The Order API stores it and shows it to the customer.

| Customers see | Meaning |
|---|---|
| `AWAITING_PAYMENT` | The order is stored, but not paid. The ESB doesn't know about it yet |
| `PAID` | It is paid and on its way to the ESB |
| `PLACED` | The warehouse has it |
| `PACKED` | It is packed |
| `ON_HOLD` | It is packed, but something needs sorting out before delivery |
| `DELIVERY_PLANNED` | It has a route |
| `CANCELLED` | The customer cancelled it, or it could not be placed. Refunds are not automated yet |
| `REJECTED` | The order itself was not valid |

An order lists the items the customer bought, who receives them and where. The recipient can be someone other than the customer. The warehouse decides how to pack them and reports the packages, with their weight and size, when the order is ready.

An order can be cancelled only until it is packed. After that it only goes forward.

## Cancelling an order

A customer can cancel an unpaid order at any time. The ESB doesn't know it yet, so the Order API cancels it alone. A paid order can be cancelled for 2 days after paying, if it isn't packed yet:

1. Order API -> `order-cancellations` -> ESB. The website shows "Cancelling".
2. The ESB asks the WMS to cancel. The WMS decides, because it may have packed the order while the message about that is still on its way.
3. If the WMS agrees, the ESB cancels the order in the CMS with the reason `CUSTOMER_REQUEST`, and the customer sees `CANCELLED`. If it refuses, the order simply goes on.

| What happens | Result |
|---|---|
| The WMS is down | Retried until it is back. The customer sees "Cancelling" |
| The CMS is down | The order counts as cancelled, and the rollback job finishes it in the CMS |
| The order is still being placed | The cancellation waits until that has worked or failed |
| The cancellation arrives before the order | The ESB remembers it, and doesn't place the order |
| A payment arrives after an unpaid order was cancelled | The order stays cancelled. The Order API logs that it needs a refund |

## How the systems talk

```
CMS <-- SOAP/XML --> ESB <-- REST/JSON --> ROS
                      |
               gRPC / protobuf
                      |
               WMS gateway (Go)
                      |
          TCP: 4-byte length + JSON
                      |
                     WMS
```

- The CMS contract is `externals/CMS/cms.wsdl` and `cms.xsd`. Gradle generates the ESB's Java classes from the schema. The running mock serves the WSDL at http://localhost:8000/ws.
- The ESB asks the CMS for the delivery address when an order is packed, so a customer can change it until then.
- The ESB logs in to Keycloak as itself (OAuth2 client credentials) and sends the token with each CMS request. CMS checks its signature, issuer, audience, expiry and role. The token is reused for about 4 minutes, and CMS keeps Keycloak's public keys for a day, so a short Keycloak outage goes unnoticed. A failed login counts as an outage, never as a rejected order.
- Keycloak's setup is in `keycloak/swiftlogistics-realm.json`. After changing it, run `docker compose up -d --force-recreate keycloak`. The admin console is at http://localhost:8180 (admin / admin). All passwords and secrets in this repo are for local development only.
- The ESB saves each status change in the same transaction as the saga, and publishes it afterwards (a transactional outbox). The Order API saves an order before it sends it. So a crash or a Kafka outage delays messages but loses none.
- The Order API has its own database and never reads the ESB's. It takes the customer from the login and the prices from its catalogue, never from the request.
- The website logs customers in at Keycloak (authorization code with PKCE), so it never sees a password. It polls the Order API for the status while an order page is open.
- The gateway keeps no state. Retries and order progress belong to the ESB.
- A WMS frame is a 4-byte big-endian length, then that many bytes of JSON, 1 MiB at most. A reply carries the `id` of its request and a `status`: `OK`, `REJECTED`, `NOT_FOUND` or `RETRY`.
- The WMS resends "order ready" until it gets `OK`, which the ESB allows only once the event is in Kafka. So an order packed while the ESB is down isn't lost.

The ESB and the gateway share `proto/wms_gateway.proto`. Gradle generates the Java code. After changing the file, run `go generate` in `goServer`, with `protoc`, `protoc-gen-go` and `protoc-gen-go-grpc` installed. CI fails if the generated code is out of date.

## Payments

There is no real payment gateway yet. The Order API has a simulated one (`orderApi/src/payments.js`), which reports to the ESB exactly as a real one would:

```
POST /webhooks/payments
x-payment-signature: t=<seconds since 1970>,v1=<hex HMAC-SHA256 of "<t>.<body>">

{"id":"pay_1","type":"payment.succeeded","orderId":"ORD-1","amount":253000,"currency":"LKR"}
```

| The ESB answers | When |
|---|---|
| 200 | Kafka has the payment, or the event is of a type it doesn't use |
| 400 or 413 | The message is unusable or larger than 64 KiB |
| 401 | The signature is missing or wrong, or more than 5 minutes old |
| 503 | Kafka is down. The gateway should send it again |

The same payment can arrive twice without harm. The Order API sends an order only if the amount and currency match.

To use a real gateway:

1. Write a class with the same `charge` method as `SimulatedGateway` that starts a payment there.
2. Point the gateway at the webhook, and give the ESB its signing secret as `PAYMENT_WEBHOOK_SECRET`.
3. Adapt `PaymentSignature` and `PaymentEvent` in the ESB to the gateway's own header and fields.

## Running it

You need Java 21, Node.js and Docker.

```
docker compose up -d --build --wait    # everything except the ESB
cd esb
./gradlew bootRun
```

### As a customer

Open http://localhost:5173 and sign up, or log in as `kamal` (password `kamal-local`) or `nimal` (`nimal-local`). Pick something, order it and pay. No card is involved. Then play the warehouse and mark the order as packed, with its number from the order page:

```
curl -X POST http://localhost:8002/orders/ORD-XXXXXXXXXX/ready -H "Content-Type: application/json" -d '{"packages":[{"weightKg":3.2,"dimensions":"40x30x10"}]}'
```

Sign-ups live in Keycloak's container, so they are gone when it is recreated. Email addresses are not verified, because there is no mail server.

To work on the website with live reload, run `docker compose stop customer-web`, then `npm install` and `npm run dev` in `customerWeb`.

The website uses the Order API, which is also at http://localhost:3001:

| Request | What it does |
|---|---|
| `GET /api/products` | Lists the products. No login needed |
| `POST /api/orders` | Creates an order, which then waits for its payment |
| `POST /api/orders/{orderId}/pay` | Pays for an order with the simulated gateway |
| `POST /api/orders/{orderId}/cancel` | Asks to cancel an order. The answer is 409 if it is packed or paid more than 2 days ago |
| `GET /api/orders` | Lists your orders with their status |
| `GET /api/orders/{orderId}` | Shows one order, its status history and whether it can be cancelled |

### Straight to Kafka

The test sender skips the login and the Order API, so these orders don't show up there. In a second terminal:

```
cd test
npm install
npm start
```

Then send an order. Use a new `orderId` each time, because repeats are skipped:

```
curl -X POST http://localhost:3000/test-order -H "Content-Type: application/json" -d '{"orderId":"ORD-1","recipient":{"name":"Kamal","phone":"0770000000"},"deliveryAddress":{"street":"1 Main St","city":"Matara","postalCode":"81000"},"items":[{"itemId":"LAPTOP-1","name":"Laptop","quantity":1,"unitPrice":250000},{"itemId":"CABLE-1","name":"USB-C cable","quantity":2,"unitPrice":1500}],"totalAmount":253000,"currency":"LKR"}'
```

Then mark it as packed in the WMS, as warehouse staff would:

```
curl -X POST http://localhost:8002/orders/ORD-1/ready -H "Content-Type: application/json" -d '{"packages":[{"weightKg":3.2,"dimensions":"40x30x10"}]}'
```

To see an outage, run `docker compose stop ros` before reporting an order as packed. The ESB keeps retrying, and the order completes once you run `docker compose start ros`. To see a rollback, run `docker compose stop wms` and send a new order. The WMS mock keeps its orders in memory, so stopping it forgets them.

After an update that adds a saga status, reset the database with `docker compose down -v`. This deletes all local orders and messages.

With everything running, `bash test/smoke-test.sh` checks the whole system, including a ROS outage.

`./gradlew test` needs none of this. It uses in-memory Kafka and H2.

## Failure handling

**While placing an order (CMS, WMS)**

| What happens | Result |
|---|---|
| Order already placed | Skipped, matched on `orderId` |
| Timeout, connection error, 408, 429 or 5xx | Retried after 1, 2 and 4 seconds from the failed step, then rolled back and dead-lettered |
| Other 4xx | Rolled back and dead-lettered at once |
| Invalid order or unreadable JSON | Dead-lettered at once, before any system is called |

Rollback cancels WMS, then CMS, skipping WMS if it was never called. It includes the step that failed, because a call that timed out may still have worked. An order the system doesn't know counts as cancelled. CMS keeps the order and marks it as cancelled, with the reason. The saga ends as `CMS_COMPENSATED` when everything is undone, or `..._COMPENSATION_FAILED` if a cancel failed. A job retries failed cancels after 1, 2, 4, 8, 16 and 32 minutes, then every hour until they succeed. It checks every 30 seconds.

Sending a message from `new-order.dlt` back to `new-order` finishes any incomplete rollback, then runs the order again from the start.

**After the order is packed (CMS for the address, then ROS)**

| What happens | Result |
|---|---|
| CMS or ROS is down (timeout, connection error, 408, 429, 502, 503, 504) | Retried until it is back, waiting up to 1 minute between tries |
| CMS or ROS fails on this order (other 5xx) | Retried after 1, 2 and 4 seconds, then put on hold |
| CMS or ROS rejects this order | Put on hold at once |

Nothing is cancelled. An order on hold has the status `ROS_ON_HOLD`, and its message is in `order-ready.dlt`. Sending that message back to `order-ready` tries the route again.

Delivery is at-least-once: a crash or a retry can repeat a call, so CMS, WMS and ROS must accept repeats.
