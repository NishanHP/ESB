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

echo "--- The CMS refuses requests without a token"
status="$(curl --silent --output /dev/null --write-out '%{http_code}' --request POST http://localhost:8000/ws)"
if [[ "$status" != 401 ]]; then
  echo "FAILED: the CMS answered $status, expected 401" >&2
  exit 1
fi
echo "ok: 401 without a token"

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

echo "--- The ESB refuses a payment message with a wrong signature"
status="$(curl --silent --output /dev/null --write-out '%{http_code}' http://localhost:8080/webhooks/payments \
  --header "x-payment-signature: t=$(date +%s),v1=$(printf '0%.0s' {1..64})" --data '{}')"
if [[ "$status" != 401 ]]; then
  echo "FAILED: the ESB answered $status, expected 401" >&2
  exit 1
fi
echo "ok: 401 for a forged payment"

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
cms_order="$(curl --fail --silent --show-error "http://localhost:8000/orders/$order")"
if [[ "$cms_order" != *'"cancelReason":"ORDER_FAILED"'* ]]; then
  echo "FAILED: the CMS did not cancel $order with a reason" >&2
  exit 1
fi
echo "ok: the CMS shows why $order was cancelled"
docker compose start wms
trap - EXIT

echo "--- A customer orders, pays and follows the status"
web="http://localhost:5173" # the website passes /api on to the Order API
login() { # <user>
  curl --fail --silent --show-error http://localhost:8180/realms/swiftlogistics/protocol/openid-connect/token \
    --data grant_type=password --data client_id=test-cli --data "username=$1" --data "password=$1-local" |
    sed -n 's/.*"access_token":"\([^"]*\)".*/\1/p'
}
kamal="$(login kamal)"
nimal="$(login nimal)"

# api_order <token> <order>: prints the HTTP status and the order
api_order() {
  curl --silent --write-out '\n%{http_code}' --header "Authorization: Bearer $1" "$web/api/orders/$2"
}

wait_for_customer_status() { # <order> <status> <seconds>
  local answer="" end=$((SECONDS + $3))
  while ((SECONDS < end)); do
    answer="$(api_order "$kamal" "$1")"
    if [[ "$answer" == *'"status":"'"$2"'","statusSince"'* ]]; then
      echo "ok: the customer sees $1 as $2"
      return
    fi
    sleep 1
  done
  echo "FAILED: the customer does not see $1 as $2: $answer" >&2
  exit 1
}

create_order() { # prints the order's ID
  curl --fail --silent --show-error "$web/api/orders" \
    --header "Authorization: Bearer $kamal" --header "Content-Type: application/json" \
    --data '{"recipient":{"name":"Kamal","phone":"0770000000"},"deliveryAddress":{"street":"1 Main St","city":"Matara"},"items":[{"itemId":"LAPTOP-1","quantity":1}]}' |
    sed -n 's/.*"orderId":"\([^"]*\)".*/\1/p'
}

do_to_order() { # <pay or cancel> <order>: prints the HTTP status
  curl --silent --output /dev/null --write-out '%{http_code}' --request POST "$web/api/orders/$2/$1" \
    --header "Authorization: Bearer $kamal"
}

expect_answer() { # <status> <expected> <what was tried>
  if [[ "$1" != "$2" ]]; then
    echo "FAILED: $3 was answered with $1, expected $2" >&2
    exit 1
  fi
  echo "ok: $3 was answered with $2"
}

order="$(create_order)"
wait_for_customer_status "$order" AWAITING_PAYMENT 5
sleep 7 # longer than the Order API waits between sends
if [[ -n "$(status_of "$order")" ]]; then
  echo "FAILED: $order reached the ESB before it was paid" >&2
  exit 1
fi
echo "ok: the order waits for its payment"
expect_answer "$(do_to_order pay "$order")" 202 "paying"
wait_for_customer_status "$order" PLACED 30
mark_packed "$order"
wait_for_customer_status "$order" DELIVERY_PLANNED 30

if [[ "$(api_order "$nimal" "$order")" != *404 ]]; then
  echo "FAILED: another customer can see $order" >&2
  exit 1
fi
echo "ok: another customer can't see it"
expect_answer "$(do_to_order cancel "$order")" 409 "cancelling a packed order"

echo "--- A customer cancels an order before it is packed"
order="$(create_order)"
expect_answer "$(do_to_order pay "$order")" 202 "paying"
wait_for_customer_status "$order" PLACED 30
expect_answer "$(do_to_order cancel "$order")" 202 "cancelling"
wait_for_customer_status "$order" CANCELLED 30
wait_for "$order" CMS_COMPENSATED 10
cms_order="$(curl --fail --silent --show-error "http://localhost:8000/orders/$order")"
if [[ "$cms_order" != *'"cancelReason":"CUSTOMER_REQUEST"'* ]]; then
  echo "FAILED: the CMS does not show that the customer cancelled $order" >&2
  exit 1
fi
echo "ok: the CMS shows that the customer cancelled it"

echo "Smoke test passed"
