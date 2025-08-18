from fastapi import FastAPI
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
