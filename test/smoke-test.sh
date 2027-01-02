#!/usr/bin/env bash
# Sends real orders through the whole system.
# Needs the containers from docker-compose.yml and a running ESB.
set -euo pipefail
cd "$(dirname "$0")/.."
export MSYS_NO_PATHCONV=1 # keeps Git Bash on Windows from rewriting the paths used inside containers

run="$(date +%s)"

send_order() {
  local payload='{"orderId":"'"$1"'","customerId":"C1","recipient":{"name":"Kamal","phone":"0770000000"},"deliveryAddress":{"street":"1 Main St","city":"Matara","postalCode":"81000"},"items":[{"itemId":"LAPTOP-1","name":"Laptop","quantity":1,"unitPrice":250000},{"itemId":"CABLE-1","name":"USB-C cable","quantity":2,"unitPrice":1500}],"totalAmount":253000,"currency":"LKR"}'
  echo '{"correlationId":"'"$1"'","payload":'"$payload"'}' |
    docker compose exec -T kafka /opt/kafka/bin/kafka-console-producer.sh \
      --bootstrap-server localhost:9092 --topic new-order
}

mark_packed() {
  curl --fail --silent --show-error --request POST "http://localhost:8002/orders/$1/ready" \
    --header "Content-Type: application/json" --data '{"packages":[{"weightKg":3.2,"dimensions":"40x30x10"}]}'
  echo
}

status_of() {
  docker compose exec -T postgres psql -U esb -d esb -tAc \
    "select status from saga_state where order_id = '$1'" 2>/dev/null | tr -d '\r' || true
}

# wait_for <order> <status> <seconds>
wait_for() {
  local status="" end=$((SECONDS + $3))
  while ((SECONDS < end)); do
    status="$(status_of "$1")"
    if [[ "$status" == "$2" ]]; then
      echo "ok: $1 is $2"
      return
    fi
    sleep 1
  done
  echo "FAILED: $1 is '${status:-missing}', expected $2" >&2
  exit 1
}

echo "--- An order is placed, packed and routed to the customer's new address"
order="SMOKE-$run-1"
send_order "$order"
wait_for "$order" WMS_ADD_PACKAGE 90 # includes the time the ESB needs to start
curl --fail --silent --show-error --output /dev/null --request PUT "http://localhost:8000/orders/$order/address" \
  --header "Content-Type: application/json" --data '{"street":"2 New St","city":"Kandy"}'
mark_packed "$order"
wait_for "$order" COMPLETED 30
delivery="$(curl --fail --silent --show-error "http://localhost:8003/ros/delivery-points/$order")"
if [[ "$delivery" != *'"2 New St"'* || "$delivery" != *'"Kamal"'* || "$delivery" != *'"weightKg":3.2'* ]]; then
  echo "FAILED: ROS got the wrong recipient, address or packages: $delivery" >&2
  exit 1
fi
echo "ok: ROS has the recipient, the new address and the packed weight"

echo "--- A packed order survives a ROS outage"
order="SMOKE-$run-2"
send_order "$order"
wait_for "$order" WMS_ADD_PACKAGE 30
trap 'docker compose start ros' EXIT
docker compose stop ros
mark_packed "$order"
wait_for "$order" ORDER_READY 30
sleep 10 # longer than the quick retries
wait_for "$order" ORDER_READY 5
docker compose start ros
trap - EXIT
wait_for "$order" COMPLETED 90

echo "--- An order that can't reach the WMS is cancelled in the CMS"
order="SMOKE-$run-3"
trap 'docker compose start wms' EXIT
docker compose stop wms
send_order "$order"
wait_for "$order" WMS_COMPENSATION_FAILED 60
if ! curl --fail --silent --show-error "http://localhost:8000/orders/$order" | grep --quiet '"cancelReason":"ORDER_FAILED"'; then
  echo "FAILED: the CMS did not cancel $order with a reason" >&2
  exit 1
fi
echo "ok: the CMS shows why $order was cancelled"
docker compose start wms
trap - EXIT

echo "Smoke test passed"
