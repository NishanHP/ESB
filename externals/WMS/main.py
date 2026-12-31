from fastapi import FastAPI, HTTPException
from pydantic import BaseModel
from typing import Optional
import logging

logging.basicConfig(level=logging.INFO)
logger = logging.getLogger(__name__)

app = FastAPI(
    title="WMS Server",
    description="A simple WMS server for managing warehouse operations",
)

class Package(BaseModel):
    packageId: str
    orderId: Optional[str] = None
    weight: Optional[float] = None
    dimensions: Optional[str] = None
    customerId: Optional[str] = None

    # Example configuration for OpenAPI documentation
    class Config:
        json_schema_extra = {
            "examples": [
                {
                    "packageId": "PKG-12345",
                    "status": "In Transit"
                }
            ]
        }

# In-memory store, cleared when the server restarts
packages = {}

@app.get("/")
def root():
    return {"message": "WMS Server is running!"}

@app.post("/wms/packages")
def create_package(package: Package):
    """
    Endpoint to simulate the creation of a new package.
    
    Args:
        package (Package): The package object sent in the request body as JSON.
        
    Returns:
        dict: A success message and the received package data.
    """
    logger.info(f"Received package: {package}")
    packages[(package.orderId, package.packageId)] = package
    return {"message": "Package created successfully", "package": package}

@app.post("/wms/packages/status")
def update_package_status(package: Package):
    """
    Endpoint to simulate the update of an existing package's status.
    
    Args:
        package (Package): The package object sent in the request body as JSON.
        
    Returns:
        dict: A success message and the updated package data.
    """
    logger.info(f"Updating package status: {package}")
    return {"message": "Package status updated successfully", "package": package}

@app.delete("/wms/packages/{order_id}")
def remove_packages(order_id: str):
    """Remove all of an order's packages. Returns 404 if it has none."""
    keys = [key for key in packages if key[0] == order_id]
    if not keys:
        raise HTTPException(status_code=404, detail="No packages for this order")
    for key in keys:
        del packages[key]
    logger.info(f"Removed {len(keys)} package(s) for order: {order_id}")
    return {"message": "Packages removed successfully", "orderId": order_id}
