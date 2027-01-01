"""A mock WMS.

Other systems talk to it over TCP only: a 4-byte big-endian length, then that many bytes of JSON.
The HTTP endpoints stand in for warehouse staff at a screen.
"""
import asyncio
import json
import logging
import os
import struct
import uuid
from contextlib import asynccontextmanager

from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field

logging.basicConfig(level=logging.INFO)
logger = logging.getLogger("wms")

COMMAND_PORT = 7000
GATEWAY_HOST, GATEWAY_PORT = os.getenv("GATEWAY_EVENTS_ADDR", "localhost:7001").rsplit(":", 1)
RESEND_SECONDS = 2
TIMEOUT_SECONDS = 15
MAX_FRAME_SIZE = 1 << 20

# In-memory store, cleared when the server restarts
orders = {}  # orderId -> {"status": "PICKING" or "READY", "items": [...], "packages": [...]}
unreported = set()  # ready orders that the gateway hasn't confirmed yet


async def read_message(reader):
    size = struct.unpack(">I", await reader.readexactly(4))[0]
    if not 0 < size <= MAX_FRAME_SIZE:
        raise ValueError(f"bad frame length {size}")
    return json.loads(await reader.readexactly(size))


async def write_message(writer, message):
    body = json.dumps(message).encode()
    writer.write(struct.pack(">I", len(body)) + body)
    await writer.drain()


def handle_command(message):
    """Returns (status, text). Repeating a command is safe."""
    order_id = message.get("orderId")
    order = orders.get(order_id)

    if message.get("type") == "ADD_ORDER":
        if not order_id or not message.get("items"):
            return "REJECTED", "orderId and items are required"
        if order is None:
            orders[order_id] = {"status": "PICKING", "items": message["items"], "packages": []}
        return "OK", ""

    if message.get("type") == "CANCEL_ORDER":
        if order is None:
            return "NOT_FOUND", "no such order"
        if order["status"] == "READY":
            return "REJECTED", "already packed"
        del orders[order_id]
        return "OK", ""

    return "REJECTED", "unknown type"


async def serve_commands(reader, writer):
    try:
        while True:
            message = await read_message(reader)
            status, text = handle_command(message)
            logger.info("%s %s: %s %s", message.get("type"), message.get("orderId"), status, text)
            await write_message(writer, {"id": message.get("id"), "status": status, "message": text})
    except asyncio.IncompleteReadError:
        pass  # the other side closed the connection
    except (ValueError, AttributeError, OSError) as e:
        logger.warning("Closing connection: %s", e)
    finally:
        writer.close()


async def report_ready(order_id):
    """Returns the gateway's answer: OK, REJECTED or RETRY."""
    reader, writer = await asyncio.open_connection(GATEWAY_HOST, int(GATEWAY_PORT))
    try:
        request_id = str(uuid.uuid4())
        await write_message(writer, {
            "id": request_id, "type": "ORDER_READY", "orderId": order_id, "packages": orders[order_id]["packages"]})
        reply = await read_message(reader)
        if reply.get("id") != request_id:
            raise ValueError("reply belongs to another request")
        return reply["status"]
    finally:
        writer.close()


async def report_ready_orders():
    """Sends each ready order until the gateway confirms it."""
    while True:
        for order_id in list(unreported):
            try:
                answer = await asyncio.wait_for(report_ready(order_id), TIMEOUT_SECONDS)
            except Exception as e:
                answer = f"{type(e).__name__}: {e}"
            logger.info("ORDER_READY %s: %s", order_id, answer)
            if answer in ("OK", "REJECTED"):
                unreported.discard(order_id)
        await asyncio.sleep(RESEND_SECONDS)


@asynccontextmanager
async def lifespan(app):
    server = await asyncio.start_server(serve_commands, "0.0.0.0", COMMAND_PORT)
    reporter = asyncio.create_task(report_ready_orders())
    yield
    reporter.cancel()
    server.close()


app = FastAPI(title="WMS mock", lifespan=lifespan)


@app.get("/")
async def root():
    return {"message": "WMS Server is running!"}


@app.get("/orders")
async def list_orders():
    return orders


class Parcel(BaseModel):
    weightKg: float = Field(gt=0)
    dimensions: str = Field(min_length=1)


class Packing(BaseModel):
    packages: list[Parcel] = Field(min_length=1)


@app.post("/orders/{order_id}/ready")
async def mark_ready(order_id: str, packing: Packing):
    """Staff finished packing. The WMS reports it to the ESB in the background."""
    if order_id not in orders:
        raise HTTPException(status_code=404, detail="No such order")
    order = orders[order_id]
    if order["status"] == "READY":
        raise HTTPException(status_code=409, detail="Already packed")
    order["packages"] = [
        {"packageId": f"{order_id}-{number}", **parcel.model_dump()}
        for number, parcel in enumerate(packing.packages, start=1)
    ]
    order["status"] = "READY"
    unreported.add(order_id)
    return order
