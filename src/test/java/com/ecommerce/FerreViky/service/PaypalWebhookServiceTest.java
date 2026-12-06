package com.ecommerce.FerreViky.service;

import com.ecommerce.FerreViky.exceptions.order.OrderExceptions.OrderNotFoundException;
import com.ecommerce.FerreViky.exceptions.order.OrderExceptions.PaymentNotCompletedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.doThrow;

@ExtendWith(MockitoExtension.class)
@DisplayName("PaypalWebhookService - webhook queueing and worker processing")
class PaypalWebhookServiceTest {

    @Mock
    PaypalService paypalService;
    @Mock
    CheckoutService checkoutService;
    @Mock
    OrderQueueService orderQueue;

    PaypalWebhookService service;

    @BeforeEach
    void setUp() {
        service = new PaypalWebhookService(paypalService, checkoutService, orderQueue,
                JsonMapper.builder().build());
    }

    //  enqueue(): the HTTP side, only queues 

    @Test
    @DisplayName("When an approved event arrives, it queues the PayPal order ID")
    void approvedEventIsQueuedWithTheOrderId() {
        service.enqueue("""
                {"id":"WH-1","event_type":"CHECKOUT.ORDER.APPROVED","resource":{"id":"PAYPAL-ORDER-1"}}
                """);

        verify(orderQueue).enqueueWebhook(OrderQueueService.WEBHOOK_APPROVED, "PAYPAL-ORDER-1");
        verifyNoInteractions(checkoutService);
    }

    @Test
    @DisplayName("When a capture event arrives, it queues the related PayPal order ID")
    void captureEventsAreQueuedWithTheRelatedOrderId() {
        for (String type : new String[]{"PAYMENT.CAPTURE.COMPLETED", "PAYMENT.CAPTURE.DENIED", "PAYMENT.CAPTURE.DECLINED"}) {
            service.enqueue("""
                    {"id":"WH-2","event_type":"%s","resource":{"id":"CAP-1",
                     "supplementary_data":{"related_ids":{"order_id":"PAYPAL-ORDER-2"}}}}
                    """.formatted(type));
        }

        org.mockito.Mockito.verify(orderQueue, org.mockito.Mockito.times(3))
                .enqueueWebhook(OrderQueueService.WEBHOOK_CAPTURE, "PAYPAL-ORDER-2");
    }

    @Test
    @DisplayName("When refunded or reversed events arrive, they are only logged")
    void refundedAndReversedEventsAreOnlyLogged() {
        service.enqueue("""
                {"id":"WH-3","event_type":"PAYMENT.CAPTURE.REFUNDED","resource":{"id":"CAP-1"}}
                """);
        service.enqueue("""
                {"id":"WH-4","event_type":"PAYMENT.CAPTURE.REVERSED","resource":{"id":"CAP-1"}}
                """);

        verifyNoInteractions(orderQueue);
    }

    @Test
    @DisplayName("When an unknown event type arrives, it is ignored")
    void unknownEventTypeIsIgnored() {
        service.enqueue("""
                {"id":"WH-5","event_type":"BILLING.PLAN.CREATED","resource":{"id":"X"}}
                """);

        verifyNoInteractions(orderQueue);
    }

    @Test
    @DisplayName("When an event has no PayPal order ID, it is ignored")
    void eventWithoutOrderIdIsIgnored() {
        service.enqueue("""
                {"id":"WH-6","event_type":"CHECKOUT.ORDER.APPROVED","resource":{}}
                """);

        verifyNoInteractions(orderQueue);
    }

    @Test
    @DisplayName("When queueing fails, the exception propagates for PayPal to retry")
    void queueFailurePropagatesSoPaypalRetries() {
        doThrow(new RuntimeException("SQS down")).when(orderQueue)
                .enqueueWebhook(OrderQueueService.WEBHOOK_APPROVED, "PAYPAL-ORDER-1");

        assertThrows(RuntimeException.class, () -> service.enqueue("""
                {"id":"WH-1","event_type":"CHECKOUT.ORDER.APPROVED","resource":{"id":"PAYPAL-ORDER-1"}}
                """));
    }

    //  processApproved / processCapture: the worker side 

    @Test
    @DisplayName("When a worker processes an approved payment, it confirms the checkout")
    void processApprovedConfirmsThePayment() {
        service.processApproved("PAYPAL-ORDER-1");

        verify(checkoutService).confirmFromWebhook("PAYPAL-ORDER-1");
    }

    @Test
    @DisplayName("When a worker receives a business payment outcome, it does not retry")
    void processApprovedConsumesBusinessOutcomesWithoutRetry() {
        doThrow(new PaymentNotCompletedException()).when(checkoutService).confirmFromWebhook("PAYPAL-ORDER-1");

        assertDoesNotThrow(() -> service.processApproved("PAYPAL-ORDER-1"));
    }

    @Test
    @DisplayName("When an approved payment references an unknown order, the message is retried")
    void processApprovedPropagatesOrderNotFoundSoTheMessageIsRetried() {
        doThrow(new OrderNotFoundException()).when(checkoutService).confirmFromWebhook("PAYPAL-ORDER-1");

        assertThrows(OrderNotFoundException.class, () -> service.processApproved("PAYPAL-ORDER-1"));
    }

    @Test
    @DisplayName("When a worker processes a capture, it reconciles the PayPal state")
    void processCaptureReconcilesWithPaypalState() {
        service.processCapture("PAYPAL-ORDER-2");

        verify(checkoutService).reconcileFromWebhook("PAYPAL-ORDER-2");
    }
}