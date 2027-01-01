[![CI](https://github.com/NishanHP/ESB/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/NishanHP/ESB/actions/workflows/ci.yml)

This is example ESB application with test servers

## How an order moves

1. **Placed:** web portal -> `new-order` -> ESB -> CMS -> WMS. The ESB then waits, possibly for hours, while the warehouse packs the order.
2. **Ready:** `order-ready` -> ESB -> ROS plans the route.

An order lists the items the customer bought, who receives them and where. The recipient can be someone other than the customer. The warehouse decides how to pack them and reports the packages, with their weight and size, when the order is ready.

An order can be cancelled only until it is packed. After that it only goes forward.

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
- The gateway keeps no state. Retries and order progress belong to the ESB.
- A WMS frame is a 4-byte big-endian length, then that many bytes of JSON, 1 MiB at most. A reply carries the `id` of its request and a `status`: `OK`, `REJECTED`, `NOT_FOUND` or `RETRY`.
- The WMS resends "order ready" until it gets `OK`, which the ESB allows only once the event is in Kafka. So an order packed while the ESB is down isn't lost.

The ESB and the gateway share `proto/wms_gateway.proto`. Gradle generates the Java code. After changing the file, run `go generate` in `goServer`, with `protoc`, `protoc-gen-go` and `protoc-gen-go-grpc` installed. CI fails if the generated code is out of date.

## Running it

You need Java 21, Node.js and Docker.

```
docker compose up -d --build --wait    # PostgreSQL, Kafka, CMS, WMS, its gateway and ROS
cd esb
./gradlew bootRun
```

In a second terminal, start the test sender:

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
