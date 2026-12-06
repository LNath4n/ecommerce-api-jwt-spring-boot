package com.ecommerce.FerreViky.scheduledJobs;

import com.ecommerce.FerreViky.exceptions.order.OrderExceptions.OrderNotFoundException;
import com.ecommerce.FerreViky.service.CheckoutService;
import com.ecommerce.FerreViky.service.OrderQueueService;
import com.ecommerce.FerreViky.service.PaypalWebhookService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageAttributeValue;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageResponse;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("OrderQueueWorker - SQS message processing")
class OrderQueueWorkerTest {

    private static final String QUEUE_URL = "http://localhost:4566/000000000000/orders-test";
    private static final String PAYPAL_ID = "5O190127TN364715T";

    @Mock
    SqsClient sqs;
    @Mock
    OrderQueueService queue;
    @Mock
    CheckoutService checkoutService;
    @Mock
    PaypalWebhookService webhookService;

    OrderQueueWorker worker;

    @BeforeEach
    void setUp() {
        lenient().when(queue.queueUrl()).thenReturn(QUEUE_URL);
        worker = new OrderQueueWorker(sqs, queue, checkoutService, webhookService, 1);
    }

    //  helpers 

    private static Message message(String type, String body) {
        Message.Builder builder = Message.builder()
                .messageId("m-1")
                .receiptHandle("rh-1")
                .body(body);
        if (type != null) {
            builder.messageAttributes(Map.of(OrderQueueService.TYPE_ATTRIBUTE,
                    MessageAttributeValue.builder().dataType("String").stringValue(type).build()));
        }
        return builder.build();
    }

    /** process() is private on purpose; it is the unit of work worth testing. */
    private void process(Message m) throws Exception {
        Method method = OrderQueueWorker.class.getDeclaredMethod("process", Message.class);
        method.setAccessible(true);
        method.invoke(worker, m);
    }

    private void assertDeleted() {
        ArgumentCaptor<DeleteMessageRequest> captor = ArgumentCaptor.forClass(DeleteMessageRequest.class);
        verify(sqs).deleteMessage(captor.capture());
        assertEquals("rh-1", captor.getValue().receiptHandle());
        assertEquals(QUEUE_URL, captor.getValue().queueUrl());
    }

    private void assertNotDeleted() {
        verify(sqs, never()).deleteMessage(any(DeleteMessageRequest.class));
    }

    //  routing 

    @Test
    @DisplayName("When an expiration message arrives, it reconciles the order and deletes the message")
    void expireOrderCallsReconcileAndDeletesTheMessage() throws Exception {
        process(message(OrderQueueService.EXPIRE_ORDER, "42"));

        verify(checkoutService).expireOrReconcile(42L);
        assertDeleted();
    }

    @Test
    @DisplayName("When a refund message arrives, it refunds the order and deletes the message")
    void refundOrderCallsRefundAndDeletesTheMessage() throws Exception {
        process(message(OrderQueueService.REFUND_ORDER, "42"));

        verify(checkoutService).refundOrder(42L);
        assertDeleted();
    }

    @Test
    @DisplayName("When an approved webhook arrives, it processes the PayPal order and deletes the message")
    void webhookApprovedCallsProcessApprovedWithThePaypalId() throws Exception {
        process(message(OrderQueueService.WEBHOOK_APPROVED, PAYPAL_ID));

        verify(webhookService).processApproved(PAYPAL_ID);
        verifyNoInteractions(checkoutService);
        assertDeleted();
    }

    @Test
    @DisplayName("When a capture webhook arrives, it reconciles the PayPal order and deletes the message")
    void webhookCaptureCallsProcessCaptureWithThePaypalId() throws Exception {
        process(message(OrderQueueService.WEBHOOK_CAPTURE, PAYPAL_ID));

        verify(webhookService).processCapture(PAYPAL_ID);
        verifyNoInteractions(checkoutService);
        assertDeleted();
    }

    //  failures: delete (drop) or keep (retry) 

    @Test
    @DisplayName("When a handler fails, the message is kept so SQS retries it")
    void failingHandlerKeepsTheMessageSoSqsRetriesIt() throws Exception {
        doThrow(new RuntimeException("PayPal timeout")).when(checkoutService).expireOrReconcile(42L);

        process(message(OrderQueueService.EXPIRE_ORDER, "42"));

        assertNotDeleted();
    }

    @Test
    @DisplayName("When a webhook handler fails, the message is kept so SQS retries it")
    void failingWebhookHandlerKeepsTheMessageSoSqsRetriesIt() throws Exception {
        doThrow(new RuntimeException("capture result unknown")).when(webhookService).processApproved(PAYPAL_ID);

        process(message(OrderQueueService.WEBHOOK_APPROVED, PAYPAL_ID));

        assertNotDeleted();
    }

    @Test
    @DisplayName("When a local order no longer exists, it discards the message")
    void localOrderThatNoLongerExistsIsDiscarded() throws Exception {
        doThrow(new OrderNotFoundException(42L)).when(checkoutService).expireOrReconcile(42L);

        process(message(OrderQueueService.EXPIRE_ORDER, "42"));

        assertDeleted();
    }

    @Test
    @DisplayName("When a webhook order is unknown, it keeps the message because checkout may not have saved it yet")
    void webhookForAnUnknownOrderIsRetriedBecauseCheckoutMayNotHaveSavedTheIdYet() throws Exception {
        doThrow(new OrderNotFoundException()).when(webhookService).processApproved(PAYPAL_ID);

        process(message(OrderQueueService.WEBHOOK_APPROVED, PAYPAL_ID));

        assertNotDeleted();
    }

    @Test
    @DisplayName("When the local order body is not numeric, it discards the message")
    void nonNumericBodyIsDiscardedBecauseRetryingCannotFixIt() throws Exception {
        process(message(OrderQueueService.EXPIRE_ORDER, "not-a-number"));

        verifyNoInteractions(checkoutService);
        assertDeleted();
    }

    @Test
    @DisplayName("When the message type is unknown, it discards the message")
    void unknownTypeIsDiscarded() throws Exception {
        process(message("SOMETHING_ELSE", "42"));

        verifyNoInteractions(checkoutService, webhookService);
        assertDeleted();
    }

    @Test
    @DisplayName("When the message type is missing, it discards the message")
    void missingTypeIsDiscarded() throws Exception {
        process(message(null, "42"));

        verifyNoInteractions(checkoutService, webhookService);
        assertDeleted();
    }

    //  polling loop and lifecycle 

    @Test
    @DisplayName("When SQS returns a message, the polling loop processes it")
    void pollLoopProcessesReceivedMessages() throws Exception {
        CountDownLatch handled = new CountDownLatch(1);
        doAnswer(inv -> {
            handled.countDown();
            return null;
        }).when(checkoutService).expireOrReconcile(42L);

        when(sqs.receiveMessage(any(ReceiveMessageRequest.class)))
                .thenReturn(ReceiveMessageResponse.builder()
                        .messages(message(OrderQueueService.EXPIRE_ORDER, "42")).build())
                .thenAnswer(inv -> {
                    Thread.sleep(10);
                    return ReceiveMessageResponse.builder().build();
                });

        worker.start();
        try {
            assertTrue(handled.await(5, TimeUnit.SECONDS), "the message should have been processed");
        } finally {
            worker.stop();
        }
    }

    @Test
    @DisplayName("When start and stop are called, the worker lifecycle changes correctly")
    void startAndStopControlTheLifecycle() throws Exception {
        CountDownLatch polled = new CountDownLatch(1);
        when(sqs.receiveMessage(any(ReceiveMessageRequest.class))).thenAnswer(inv -> {
            polled.countDown();
            Thread.sleep(10);
            return ReceiveMessageResponse.builder().build();
        });

        assertFalse(worker.isRunning());
        worker.start();
        assertTrue(worker.isRunning());
        assertTrue(polled.await(5, TimeUnit.SECONDS), "the loop should have polled SQS");
        worker.stop();
        assertFalse(worker.isRunning());
    }
}