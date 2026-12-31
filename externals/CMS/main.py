from fastapi import FastAPI, HTTPException
from pydantic import BaseModel
from typing import Optional
import logging

logging.basicConfig(level=logging.INFO)
logger = logging.getLogger(__name__)

app = FastAPI(
    title="CMS Server",
    description="A simple CMS server for managing items",
)

#pydantic model for request body
class Order(BaseModel):
    orderId: str
    status: str

    # Example configuration for OpenAPI documentation
    class Config:
        json_schema_extra = {
            "examples": [
                {
                    "orderId": "ORD-12345",
                    "status": "PROCESSING",
                }
            ]
        }


# In-memory store, cleared when the server restarts
orders = {}

@app.get("/")
def root():
    return {"message": "CMS Server is running!"}

@app.post("/cms/orders")
def create_order(order: Order):
    """
    Endpoint to simulate the creation of a new order.
    
    Args:
        order (Order): The order object sent in the request body as JSON.
        
    Returns:
        dict: A success message and the received order data.
    """
    logger.info(f"Received order: {order}")
    orders[order.orderId] = order
    return {"message": "Order created successfully", "order": order}

@app.post("/cms/orders/update")
def update_order(order: Order):
    """
    Endpoint to simulate the update of an existing order.
    
    Args:
        order (Order): The order object sent in the request body as JSON.
        
    Returns:
        dict: A success message and the updated order data.
    """
    logger.info(f"Updating order: {order}")
    return {"message": "Order updated successfully", "order": order}

@app.delete("/cms/orders/{order_id}")
def cancel_order(order_id: str):
    """Cancel an order. Returns 404 if it doesn't exist."""
    if orders.pop(order_id, None) is None:
        raise HTTPException(status_code=404, detail="Order not found")
    logger.info(f"Cancelled order: {order_id}")
    return {"message": "Order cancelled successfully", "orderId": order_id}
