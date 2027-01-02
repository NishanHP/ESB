"""A mock CMS.

Other systems talk to it over SOAP 1.1 at /ws only. The contract is cms.wsdl and cms.xsd.
Each request needs a Keycloak token with the order-manager role. Reading the WSDL doesn't.
The other HTTP endpoints stand in for customer service staff at a screen.
"""
import logging
from pathlib import Path
from xml.etree import ElementTree as ET

import xmlschema
from defusedxml.common import DefusedXmlException
from defusedxml.ElementTree import fromstring
from fastapi import Depends, FastAPI, HTTPException, Request, Response
from fastapi.concurrency import run_in_threadpool
from fastapi.responses import FileResponse
from pydantic import BaseModel, Field

from auth import require_role

logging.basicConfig(level=logging.INFO)
logger = logging.getLogger("cms")

SOAP = "http://schemas.xmlsoap.org/soap/envelope/"
CMS = "http://swiftlogistics.com/cms/v1"
FOLDER = Path(__file__).parent
SCHEMA = xmlschema.XMLSchema(FOLDER / "cms.xsd")
ET.register_namespace("soap", SOAP)
ET.register_namespace("cms", CMS)

# In-memory store, cleared when the server restarts
orders = {}  # orderId -> the fields of CreateOrderRequest, plus the status

app = FastAPI(title="CMS mock")


class CmsError(Exception):
    def __init__(self, code, message):
        super().__init__(message)
        self.code = code


def text(parent, name):
    return parent.findtext(f"{{{CMS}}}{name}")


def read(parent, name):
    """Returns the fields inside an element, such as the street and city of an address."""
    return {child.tag.removeprefix(f"{{{CMS}}}"): child.text for child in parent.find(f"{{{CMS}}}{name}")}


def find_order(order_id):
    if order_id not in orders:
        raise CmsError("ORDER_NOT_FOUND", f"no order {order_id}")
    return orders[order_id]


def create_order(request):
    order_id = text(request, "orderId")
    if order_id not in orders or orders[order_id]["status"] == "CANCELLED":
        fields = ("orderId", "customerId", "orderedAt", "totalAmount", "currency")
        orders[order_id] = {name: text(request, name) for name in fields} | {
            "recipient": read(request, "recipient"),
            "deliveryAddress": read(request, "deliveryAddress"),
            "items": [{name: text(item, name) for name in ("itemId", "name", "quantity", "unitPrice")}
                      for item in request.iterfind(f"{{{CMS}}}item")],
            "status": "ACTIVE",
        }
    return {"orderId": order_id, "status": orders[order_id]["status"]}


def cancel_order(request):
    order = find_order(text(request, "orderId"))
    if order["status"] != "CANCELLED":
        order["status"] = "CANCELLED"
        order["cancelReason"] = text(request, "reason")
    return {"orderId": order["orderId"], "status": order["status"]}


def get_order(request):
    order = find_order(text(request, "orderId"))
    return {name: order[name] for name in ("orderId", "customerId", "recipient", "deliveryAddress", "status")}


OPERATIONS = {"CreateOrder": create_order, "CancelOrder": cancel_order, "GetOrder": get_order}


def add_cms_element(parent, name, fields):
    element = ET.SubElement(parent, f"{{{CMS}}}{name}")
    for field, value in fields.items():
        if isinstance(value, dict):
            add_cms_element(element, field, value)
        else:
            ET.SubElement(element, f"{{{CMS}}}{field}").text = value


def soap_response(add_content, status_code=200):
    envelope = ET.Element(f"{{{SOAP}}}Envelope")
    add_content(ET.SubElement(envelope, f"{{{SOAP}}}Body"))
    content = ET.tostring(envelope, encoding="utf-8", xml_declaration=True)
    return Response(content, status_code=status_code, media_type="text/xml; charset=utf-8")


def soap_fault(error):
    def add_fault(body):
        fault = ET.SubElement(body, f"{{{SOAP}}}Fault")
        ET.SubElement(fault, "faultcode").text = "soap:Client"
        ET.SubElement(fault, "faultstring").text = str(error)
        add_cms_element(ET.SubElement(fault, "detail"), "CmsFault", {"code": error.code, "message": str(error)})

    return soap_response(add_fault, status_code=500)  # SOAP 1.1 sends every fault as a 500


def handle(content):
    try:
        try:
            body = fromstring(content).find(f"{{{SOAP}}}Body")
        except (ET.ParseError, DefusedXmlException) as e:
            raise CmsError("INVALID_REQUEST", "unreadable XML") from e
        request = body[0] if body is not None and len(body) else None
        if request is None:
            raise CmsError("INVALID_REQUEST", "empty SOAP body")

        name = request.tag.removeprefix(f"{{{CMS}}}").removesuffix("Request")
        if name not in OPERATIONS:
            raise CmsError("INVALID_REQUEST", "unknown operation")
        for error in SCHEMA.iter_errors(request):
            raise CmsError("INVALID_REQUEST", f"{error.elem.tag.split("}")[-1]}: {error.reason}")
        result = OPERATIONS[name](request)
        logger.info("%s %s: %s", name, result["orderId"], result["status"])
        return soap_response(lambda body: add_cms_element(body, f"{name}Response", result))
    except CmsError as e:
        logger.info("Fault %s: %s", e.code, e)
        return soap_fault(e)


@app.post("/ws", dependencies=[Depends(require_role("order-manager"))])
async def soap_endpoint(request: Request):
    return await run_in_threadpool(handle, await request.body())


@app.get("/ws")
def wsdl():
    return FileResponse(FOLDER / "cms.wsdl", media_type="text/xml")


@app.get("/cms.xsd")
def xsd():
    return FileResponse(FOLDER / "cms.xsd", media_type="text/xml")


@app.get("/")
def root():
    return {"message": "CMS Server is running!"}


@app.get("/orders")
def list_orders():
    return orders


class Address(BaseModel):
    street: str = Field(min_length=1)
    city: str = Field(min_length=1)
    postalCode: str | None = Field(default=None, min_length=1)


@app.get("/orders/{order_id}")
def show_order(order_id: str):
    if order_id not in orders:
        raise HTTPException(status_code=404, detail="No such order")
    return orders[order_id]


@app.put("/orders/{order_id}/address")
def change_address(order_id: str, address: Address):
    """The customer moved. It counts until the order is packed."""
    if order_id not in orders:
        raise HTTPException(status_code=404, detail="No such order")
    orders[order_id]["deliveryAddress"] = address.model_dump(exclude_none=True)
    return orders[order_id]
