package com.swiftlogic.esb.Adaptor;

import com.swiftlogic.esb.Exceptions.IntegrationException;
import com.swiftlogic.esb.Exceptions.NonRetryableIntegrationException;
import com.swiftlogic.esb.Exceptions.RetryableIntegrationException;
import com.swiftlogic.esb.Exceptions.ServiceOutageException;
import com.swiftlogic.esb.Models.Address;
import com.swiftlogic.esb.Models.DeliveryDetails;
import com.swiftlogic.esb.Models.Order;
import com.swiftlogic.esb.Models.OrderItem;
import com.swiftlogic.esb.Models.Recipient;
import com.swiftlogic.esb.cms.CancelOrderRequest;
import com.swiftlogic.esb.cms.CmsAddress;
import com.swiftlogic.esb.cms.CmsCancelReason;
import com.swiftlogic.esb.cms.CmsFault;
import com.swiftlogic.esb.cms.CmsFaultCode;
import com.swiftlogic.esb.cms.CmsOrderItem;
import com.swiftlogic.esb.cms.CmsOrderStatus;
import com.swiftlogic.esb.cms.CmsRecipient;
import com.swiftlogic.esb.cms.CreateOrderRequest;
import com.swiftlogic.esb.cms.GetOrderResponse;
import com.swiftlogic.esb.cms.ObjectFactory;
import com.swiftlogic.esb.cms.OrderIdRequest;
import jakarta.xml.bind.JAXBElement;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.oxm.XmlMappingException;
import org.springframework.stereotype.Component;
import org.springframework.ws.client.WebServiceClientException;
import org.springframework.ws.client.WebServiceIOException;
import org.springframework.ws.client.WebServiceTransportException;
import org.springframework.ws.client.core.WebServiceTemplate;
import org.springframework.ws.soap.SoapFaultDetail;
import org.springframework.ws.soap.SoapFaultDetailElement;
import org.springframework.ws.soap.client.SoapFaultClientException;

import javax.xml.datatype.DatatypeFactory;
import java.util.Iterator;

/** Calls the CMS over SOAP. The request and response classes are generated from cms.xsd. */
@Component
@RequiredArgsConstructor
@Slf4j
public class CmsAdaptorClient {

    private static final ObjectFactory CMS = new ObjectFactory();
    private static final DatatypeFactory DATES = DatatypeFactory.newDefaultInstance();

    private final WebServiceTemplate cmsTemplate;
    private final ServiceTokenProvider tokens;

    public void createOrder(Order order) {
        CreateOrderRequest request = new CreateOrderRequest();
        request.setOrderId(order.getOrderId());
        request.setCustomerId(order.getCustomerId());
        request.setRecipient(toCms(order.getRecipient()));
        request.setDeliveryAddress(toCms(order.getDeliveryAddress()));
        request.setOrderedAt(DATES.newXMLGregorianCalendar(order.getOrderDate().toString()));
        for (OrderItem item : order.getItems()) {
            CmsOrderItem cmsItem = new CmsOrderItem();
            cmsItem.setItemId(item.getItemId());
            cmsItem.setName(item.getName());
            cmsItem.setQuantity(item.getQuantity());
            cmsItem.setUnitPrice(item.getUnitPrice());
            request.getItem().add(cmsItem);
        }
        request.setTotalAmount(order.getTotalAmount());
        request.setCurrency(order.getCurrency());
        call(request);
    }

    /** Marks an order as cancelled. An order the CMS doesn't know counts as cancelled. */
    public void cancelOrder(String orderId, CmsCancelReason reason) {
        CancelOrderRequest request = new CancelOrderRequest();
        request.setOrderId(orderId);
        request.setReason(reason);
        try {
            call(request);
        } catch (NonRetryableIntegrationException e) {
            if (!(e.getCause() instanceof SoapFaultClientException fault)
                    || faultCodeOf(fault) != CmsFaultCode.ORDER_NOT_FOUND) {
                throw e;
            }
            log.info("Order {} was not in CMS, nothing to cancel", orderId);
        }
    }

    /** Returns where the order goes now, which may have changed since it was placed. */
    public DeliveryDetails getDeliveryDetails(String orderId) {
        OrderIdRequest request = new OrderIdRequest();
        request.setOrderId(orderId);
        GetOrderResponse order = (GetOrderResponse) call(CMS.createGetOrderRequest(request));
        if (order.getStatus() == null) {
            // Java reads a status that isn't in our copy of the contract as null
            throw new NonRetryableIntegrationException("CMS", "CMS sent an unknown status for order " + orderId, null);
        }
        if (order.getStatus() == CmsOrderStatus.CANCELLED) {
            throw new NonRetryableIntegrationException("CMS", "Order " + orderId + " is cancelled in CMS", null);
        }
        CmsRecipient recipient = order.getRecipient();
        CmsAddress address = order.getDeliveryAddress();
        return new DeliveryDetails(
                new Recipient(recipient.getName(), recipient.getPhone()),
                new Address(address.getStreet(), address.getCity(), address.getPostalCode()));
    }

    private Object call(Object request) {
        try {
            Object response = cmsTemplate.marshalSendAndReceive(request);
            if (response == null) {
                throw new RetryableIntegrationException("CMS", "CMS sent an empty response", null);
            }
            return response instanceof JAXBElement<?> element ? element.getValue() : response;
        } catch (WebServiceClientException | XmlMappingException e) {
            throw toIntegrationException(e);
        }
    }

    private IntegrationException toIntegrationException(Exception e) {
        if (e instanceof WebServiceTransportException) {
            // An HTTP error that isn't a SOAP fault. CMS may have refused the token, so the retry gets a new one.
            tokens.forgetToken();
        }
        if (e instanceof WebServiceIOException || e instanceof WebServiceTransportException) {
            return new ServiceOutageException("CMS", "CMS is unavailable: " + e.getMessage(), e);
        }
        if (e instanceof SoapFaultClientException fault && faultCodeOf(fault) != null) {
            return new NonRetryableIntegrationException("CMS", "CMS rejected the request: " + e.getMessage(), e);
        }
        // A fault the contract doesn't describe, or a response that can't be read
        return new RetryableIntegrationException("CMS", "CMS had an error: " + e.getMessage(), e);
    }

    /** Returns the code from the fault's detail, or null if it has none. */
    private CmsFaultCode faultCodeOf(SoapFaultClientException e) {
        SoapFaultDetail detail = e.getSoapFault() == null ? null : e.getSoapFault().getFaultDetail();
        if (detail == null) {
            return null;
        }
        for (Iterator<SoapFaultDetailElement> entries = detail.getDetailEntries(); entries.hasNext(); ) {
            try {
                if (cmsTemplate.getUnmarshaller().unmarshal(entries.next().getSource()) instanceof CmsFault fault) {
                    return fault.getCode();
                }
            } catch (XmlMappingException | java.io.IOException unreadable) {
                log.debug("Ignoring an unknown fault detail from CMS", unreadable);
            }
        }
        return null;
    }

    private static CmsRecipient toCms(Recipient recipient) {
        CmsRecipient result = new CmsRecipient();
        result.setName(recipient.getName());
        result.setPhone(recipient.getPhone());
        return result;
    }

    private static CmsAddress toCms(Address address) {
        CmsAddress result = new CmsAddress();
        result.setStreet(address.getStreet());
        result.setCity(address.getCity());
        // An empty postal code breaks the contract, so leave it out
        String postalCode = address.getPostalCode();
        result.setPostalCode(postalCode == null || postalCode.isBlank() ? null : postalCode);
        return result;
    }
}
