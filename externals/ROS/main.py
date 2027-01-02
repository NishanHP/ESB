import logging
from typing import Optional

from fastapi import FastAPI, HTTPException
from pydantic import BaseModel

logging.basicConfig(level=logging.INFO)
logger = logging.getLogger(__name__)

app = FastAPI(
    title="ROS Server",
    description="A simple ROS server for managing route operations",
)

class DeliveryPoint(BaseModel):
    address: str
    latitude: float
    longitude: float
    notes: Optional[str] = None

class Package(BaseModel):
    packageId: str
    weightKg: float
    dimensions: str

class Recipient(BaseModel):
    name: str
    phone: str

class Address(BaseModel):
    street: str
    city: str
    postalCode: Optional[str] = None

class Order(BaseModel):
    orderId: str
    recipient: Recipient
    address: Address
    packages: list[Package]

# Create the FastAPI application instance.
app = FastAPI(
    title="ROS Adaptor Server",
    description="A FastAPI server to handle logistics requests from a Spring Boot Feign client.",
    version="1.0.0"
)


# In-memory store, cleared when the server restarts
delivery_points = {}

@app.post("/ros/delivery-points")
async def add_delivery_points(order: Order):
    """
    This endpoint mimics the 'addDeliveryPoints' method.
    It receives an 'Order' object and processes the delivery points.
    """
    print(f"Received request to add delivery points for Order ID: {order.orderId}")
    delivery_points[order.orderId] = order

    return {"message": "Delivery points received successfully."}


@app.post("/ros/routes/optimize")
async def optimize_routes(order: Order):
    """
    This endpoint mimics the 'optimizeRoutes' method.
    It receives an 'Order' object and triggers a route optimization process.
    """
    print(f"Received request to optimize routes for Order ID: {order.orderId}")

    return {"message": "Route optimization process started successfully."}


@app.get("/ros/delivery-points/{order_id}")
async def get_delivery_point(order_id: str):
    """Return who receives an order, where it goes and what to load."""
    if order_id not in delivery_points:
        raise HTTPException(status_code=404, detail="No delivery points for this order")
    return delivery_points[order_id]


@app.delete("/ros/delivery-points/{order_id}")
async def remove_delivery_points(order_id: str):
    """Remove an order's delivery points. Returns 404 if it has none."""
    if delivery_points.pop(order_id, None) is None:
        raise HTTPException(status_code=404, detail="No delivery points for this order")
    print(f"Removed delivery points for Order ID: {order_id}")
    return {"message": "Delivery points removed successfully."}


@app.get("/")
async def read_root():
    """
    A simple root endpoint to confirm the server is running.
    """
    return {"message": "ROS Adaptor Server is running and healthy!"}
