from fastapi import FastAPI
from pydantic import BaseModel
from typing import Optional
import logging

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

class Order(BaseModel):
    orderId: str
    address: str

# Create the FastAPI application instance.
app = FastAPI(
    title="ROS Adaptor Server",
    description="A FastAPI server to handle logistics requests from a Spring Boot Feign client.",
    version="1.0.0"
)


@app.post("/ros/delivery-points")
async def add_delivery_points(order: Order):
    """
    This endpoint mimics the 'addDeliveryPoints' method.
    It receives an 'Order' object and processes the delivery points.
    """
    print(f"Received request to add delivery points for Order ID: {order.orderId}")
    print(f"Number of delivery points: {len(order.address)}")

    return {"message": "Delivery points received successfully."}


@app.post("/ros/routes/optimize")
async def optimize_routes(order: Order):
    """
    This endpoint mimics the 'optimizeRoutes' method.
    It receives an 'Order' object and triggers a route optimization process.
    """
    print(f"Received request to optimize routes for Order ID: {order.order_id}")

    return {"message": "Route optimization process started successfully."}


@app.get("/")
async def read_root():
    """
    A simple root endpoint to confirm the server is running.
    """
    return {"message": "ROS Adaptor Server is running and healthy!"}
