package com.swiftlogic.esb;

import com.swiftlogic.esb.Adaptor.CmsAdaptorClient;
import com.swiftlogic.esb.Config.CmsConfig;
import com.swiftlogic.esb.Exceptions.NonRetryableIntegrationException;
import com.swiftlogic.esb.Exceptions.RetryableIntegrationException;
import com.swiftlogic.esb.Exceptions.ServiceOutageException;
import com.swiftlogic.esb.Models.Order;
import com.swiftlogic.esb.Models.OrderItem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.ws.client.core.WebServiceTemplate;
import org.springframework.ws.test.client.MockWebServiceServer;
import org.springframework.ws.test.client.ResponseCreator;
import org.springframework.xml.transform.StringSource;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.ws.test.client.RequestMatchers.anything;
import static org.springframework.ws.test.client.RequestMatchers.validPayload;
import static org.springframework.ws.test.client.RequestMatchers.xpath;
import static org.springframework.ws.test.client.ResponseCreators.withError;
import static org.springframework.ws.test.client.ResponseCreators.withException;
import static org.springframework.ws.test.client.ResponseCreators.withPayload;
import static org.springframework.ws.test.client.ResponseCreators.withServerOrReceiverFault;
import static org.springframework.ws.test.client.ResponseCreators.withSoapEnvelope;

class CmsAdaptorClientTest {

    private static final Resource SCHEMA = new FileSystemResource("../externals/CMS/cms.xsd");
    private static final Map<String, String> CMS = Map.of("c", "http://swiftlogistics.com/cms/v1");

    private MockWebServiceServer server;
    private CmsAdaptorClient cms;

    @BeforeEach
    void setUp() throws Exception {
        CmsConfig config = new CmsConfig();
        var marshaller = config.cmsMarshaller();
        marshaller.afterPropertiesSet();
        WebServiceTemplate template = config.cmsTemplate(marshaller, "http://cms/ws");
        server = MockWebServiceServer.createServer(template);
        cms = new CmsAdaptorClient(template);
    }

    @Test
    void createsAnOrderThatMatchesTheContract() throws IOException {
        server.expect(validPayload(SCHEMA))
                .andExpect(xpath("/c:CreateOrderRequest/c:orderId", CMS).evaluatesTo("O1"))
                .andExpect(xpath("/c:CreateOrderRequest/c:deliveryAddress", CMS).evaluatesTo("1 Main St & Co"))
                .andExpect(xpath("count(/c:CreateOrderRequest/c:item)", CMS).evaluatesTo(2))
                .andExpect(xpath("/c:CreateOrderRequest/c:item[2]/c:quantity", CMS).evaluatesTo("2"))
                .andExpect(xpath("/c:CreateOrderRequest/c:totalAmount", CMS).evaluatesTo("253000.00"))
                .andRespond(payload("""
                        <CreateOrderResponse xmlns="http://swiftlogistics.com/cms/v1">
                            <orderId>O1</orderId><status>ACTIVE</status>
                        </CreateOrderResponse>"""));

        cms.createOrder(order());

        server.verify();
    }

    @Test
    void cancelsAnOrder() throws IOException {
        server.expect(validPayload(SCHEMA))
                .andExpect(xpath("/c:CancelOrderRequest/c:orderId", CMS).evaluatesTo("O1"))
                .andRespond(payload("""
                        <CancelOrderResponse xmlns="http://swiftlogistics.com/cms/v1">
                            <orderId>O1</orderId><status>CANCELLED</status>
                        </CancelOrderResponse>"""));

        cms.cancelOrder("O1");

        server.verify();
    }

    @Test
    void cancellingAnUnknownOrderIsFine() {
        server.expect(anything()).andRespond(fault("ORDER_NOT_FOUND"));
        assertThatCode(() -> cms.cancelOrder("O1")).doesNotThrowAnyException();
    }

    @Test
    void readsTheCurrentAddress() throws IOException {
        server.expect(validPayload(SCHEMA)).andRespond(order("ACTIVE"));
        assertThat(cms.getDeliveryAddress("O1")).isEqualTo("2 New St");
    }

    @Test
    void cancelledOrderHasNoDeliveryAddress() {
        server.expect(anything()).andRespond(order("CANCELLED"));
        assertThatThrownBy(() -> cms.getDeliveryAddress("O1")).isInstanceOf(NonRetryableIntegrationException.class);
    }

    @Test
    void unknownStatusIsNotMistakenForACancelledOrder() {
        server.expect(anything()).andRespond(order("SUSPENDED"));
        assertThatThrownBy(() -> cms.getDeliveryAddress("O1"))
                .isInstanceOf(NonRetryableIntegrationException.class).hasMessageContaining("unknown status");
    }

    @Test
    void faultsFromTheContractAreNotRetried() {
        server.expect(anything()).andRespond(fault("INVALID_REQUEST"));
        assertThatThrownBy(() -> cms.createOrder(order())).isInstanceOf(NonRetryableIntegrationException.class);

        server.reset();
        server.expect(anything()).andRespond(fault("INVALID_REQUEST"));
        assertThatThrownBy(() -> cms.cancelOrder("O1")).isInstanceOf(NonRetryableIntegrationException.class);
    }

    @Test
    void otherFaultsAreRetriedButAreNotAnOutage() {
        server.expect(anything()).andRespond(withServerOrReceiverFault("database error", Locale.ENGLISH));
        assertThatThrownBy(() -> cms.createOrder(order())).isExactlyInstanceOf(RetryableIntegrationException.class);
    }

    @Test
    void connectionProblemsAreAnOutage() {
        server.expect(anything()).andRespond(withException(new IOException("connection refused")));
        assertThatThrownBy(() -> cms.createOrder(order())).isInstanceOf(ServiceOutageException.class);

        server.reset();
        server.expect(anything()).andRespond(withError("Service Unavailable [503]"));
        assertThatThrownBy(() -> cms.createOrder(order())).isInstanceOf(ServiceOutageException.class);
    }

    private static Order order() {
        return Order.builder().orderId("O1").customerId("C1").customerAddress("1 Main St & Co")
                .orderDate(Instant.parse("2027-01-01T06:30:00Z"))
                .items(List.of(
                        new OrderItem("I1", "Laptop", 1, new BigDecimal("250000.00")),
                        new OrderItem("I2", "Cable", 2, new BigDecimal("1500.00"))))
                .totalAmount(new BigDecimal("253000.00")).currency("LKR").build();
    }

    private static ResponseCreator payload(String xml) {
        return withPayload(new StringSource(xml));
    }

    private static ResponseCreator order(String status) {
        return payload("""
                <GetOrderResponse xmlns="http://swiftlogistics.com/cms/v1">
                    <orderId>O1</orderId><customerId>C1</customerId>
                    <deliveryAddress>2 New St</deliveryAddress><status>%s</status>
                </GetOrderResponse>""".formatted(status));
    }

    private static ResponseCreator fault(String code) {
        return withSoapEnvelope(new StringSource("""
                <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"><soap:Body><soap:Fault>
                    <faultcode>soap:Client</faultcode><faultstring>refused</faultstring>
                    <detail><CmsFault xmlns="http://swiftlogistics.com/cms/v1">
                        <code>%s</code><message>refused</message>
                    </CmsFault></detail>
                </soap:Fault></soap:Body></soap:Envelope>""".formatted(code)));
    }
}
