from fastapi import FastAPI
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

app.get("/")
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