This is example ESB application with test servers

The esb only support one flow right now
Web protal -> esb -> saga orchestrator -> CMS -> WMS -> ROS
Protocol conversion is not integrated yet. all the requests are going using REST/JSON

## Running it

You need Java 21, Node.js and Docker.

```
docker compose up -d --build --wait    # PostgreSQL, Kafka, CMS, WMS and ROS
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
curl -X POST http://localhost:3000/test-order -H "Content-Type: application/json" -d '{"orderId":"ORD-1","customerAddress":"1 Main St","packages":[{"packageId":"PKG1","weight":2.5}]}'
```

To see a rollback, run `docker compose stop ros` and send another order. After about 7 seconds of retries, the ESB cancels it in WMS and CMS. The saga ends as `ROS_COMPENSATION_FAILED`, because ROS can't be reached to confirm its cancel.

`./gradlew test` needs none of this. It uses in-memory Kafka and H2.

## Failure handling

| What happens | Result |
|---|---|
| Order already completed | Skipped, matched on `orderId` |
| Timeout, connection error, 408, 429 or 5xx | Retried after 1, 2 and 4 seconds from the failed step, then rolled back and dead-lettered |
| Other 4xx | Rolled back and dead-lettered at once |
| Invalid order or unreadable JSON | Dead-lettered at once, before any system is called |

**Rollback** cancels ROS, WMS and CMS in that order, skipping systems that were never called. It includes the step that failed, because a call that timed out may still have worked. A 404 counts as already cancelled. The saga ends as `CMS_COMPENSATED` when everything is undone, or `..._COMPENSATION_FAILED` if a cancel failed. Failed cancels are not retried automatically.

Dead-lettered messages go to `new-order.dlt`. Sending one back to `new-order` finishes any incomplete rollback, then runs the order again from the start.

Delivery is at-least-once: a crash or a retry can repeat a call, so CMS, WMS and ROS must accept repeats.
