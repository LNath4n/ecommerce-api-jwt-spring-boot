package com.ecommerce.FerreViky.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.CreateQueueRequest;
import software.amazon.awssdk.services.sqs.model.CreateQueueResponse;
import software.amazon.awssdk.services.sqs.model.GetQueueAttributesRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueAttributesResponse;
import software.amazon.awssdk.services.sqs.model.GetQueueUrlRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueUrlResponse;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("OrderQueueService - SQS message publishing")
class OrderQueueServiceTest {

    private static final String QUEUE_URL = "http://localhost:4566/000000000000/orders-test";

    @Mock
    SqsClient sqs;

    OrderQueueService service;

    @BeforeEach
    void setUp() {
        // Prod mode (create-queues=false): the queue already exists and only its URL is resolved
        when(sqs.getQueueUrl(ArgumentMatchers.<Consumer<GetQueueUrlRequest.Builder>>any()))
                .thenReturn(GetQueueUrlResponse.builder().queueUrl(QUEUE_URL).build());

        service = new OrderQueueService(sqs, "orders-test", "dlq-test", 5, false);
        service.init();
    }

    private SendMessageRequest sentMessage() {
        ArgumentCaptor<SendMessageRequest> captor = ArgumentCaptor.forClass(SendMessageRequest.class);
        verify(sqs).sendMessage(captor.capture());
        return captor.getValue();
    }

    private static String typeOf(SendMessageRequest request) {
        return request.messageAttributes().get(OrderQueueService.TYPE_ATTRIBUTE).stringValue();
    }

    @Test
    @DisplayName("When production mode initializes, it resolves the existing queue URL")
    void initResolvesTheQueueUrlInProdMode() {
        assertEquals(QUEUE_URL, service.queueUrl());
    }

    @Test
    @DisplayName("When the production queue does not exist, initialization fails")
    void initFailsFastWhenTheQueueDoesNotExist() {
        SqsClient other = org.mockito.Mockito.mock(SqsClient.class);
        when(other.getQueueUrl(ArgumentMatchers.<Consumer<GetQueueUrlRequest.Builder>>any()))
                .thenThrow(new RuntimeException("queue does not exist"));

        OrderQueueService broken = new OrderQueueService(other, "orders-test", "dlq-test", 5, false);

        assertThrows(RuntimeException.class, broken::init);
    }

    @Test
    @DisplayName("When development mode initializes, it creates the DLQ and the main queue")
    void initCreatesDlqAndMainQueueWithRedrivePolicyInDevMode() {
        SqsClient dev = org.mockito.Mockito.mock(SqsClient.class);
        String dlqArn = "arn:aws:sqs:us-east-1:000000000000:dlq-test";

        when(dev.createQueue(any(CreateQueueRequest.class)))
                .thenReturn(CreateQueueResponse.builder().queueUrl("http://q/dlq-test").build(),
                        CreateQueueResponse.builder().queueUrl(QUEUE_URL).build());
        when(dev.getQueueAttributes(any(GetQueueAttributesRequest.class)))
                .thenReturn(GetQueueAttributesResponse.builder()
                        .attributes(Map.of(QueueAttributeName.QUEUE_ARN, dlqArn)).build());

        OrderQueueService devService = new OrderQueueService(dev, "orders-test", "dlq-test", 5, true);
        devService.init();

        ArgumentCaptor<CreateQueueRequest> captor = ArgumentCaptor.forClass(CreateQueueRequest.class);
        org.mockito.Mockito.verify(dev, org.mockito.Mockito.times(2)).createQueue(captor.capture());
        List<CreateQueueRequest> created = captor.getAllValues();

        assertEquals("dlq-test", created.get(0).queueName());
        assertEquals("orders-test", created.get(1).queueName());

        String redrive = created.get(1).attributes().get(QueueAttributeName.REDRIVE_POLICY);
        assertTrue(redrive.contains(dlqArn), "redrive policy must point to the DLQ");
        assertTrue(redrive.contains("\"maxReceiveCount\":\"5\""), "redrive policy must carry maxReceiveCount");
        assertEquals(QUEUE_URL, devService.queueUrl());
    }

    @Test
    @DisplayName("When an expiration message is sent, it carries the type, body and delay")
    void expirationMessageCarriesTypeBodyAndDelay() {
        service.enqueueExpiration(42L, 120);

        SendMessageRequest sent = sentMessage();
        assertEquals(QUEUE_URL, sent.queueUrl());
        assertEquals("42", sent.messageBody());
        assertEquals(120, sent.delaySeconds());
        assertEquals(OrderQueueService.EXPIRE_ORDER, typeOf(sent));
    }

    @Test
    @DisplayName("When the expiration delay exceeds the SQS maximum, it is capped at 900 seconds")
    void expirationDelayIsCappedAtTheSqsMaximum() {
        service.enqueueExpiration(42L, 5000);

        assertEquals(900, sentMessage().delaySeconds());
    }

    @Test
    @DisplayName("When a refund message is sent, it uses the refund type and never a negative delay")
    void refundMessageUsesTheRefundTypeAndNeverANegativeDelay() {
        service.enqueueRefund(7L, -5);

        SendMessageRequest sent = sentMessage();
        assertEquals("7", sent.messageBody());
        assertEquals(0, sent.delaySeconds());
        assertEquals(OrderQueueService.REFUND_ORDER, typeOf(sent));
    }

    @Test
    @DisplayName("When a webhook message is sent, it carries the PayPal order ID without delay")
    void webhookMessageCarriesThePaypalOrderIdWithoutDelay() {
        service.enqueueWebhook(OrderQueueService.WEBHOOK_APPROVED, "5O190127TN364715T");

        SendMessageRequest sent = sentMessage();
        assertEquals("5O190127TN364715T", sent.messageBody());
        assertEquals(0, sent.delaySeconds());
        assertEquals(OrderQueueService.WEBHOOK_APPROVED, typeOf(sent));
    }

    @Test
    @DisplayName("When SQS fails for an expiration message, the method does not throw")
    void sqsFailureOnExpirationIsSwallowedBecauseTheSweeperCoversIt() {
        when(sqs.sendMessage(any(SendMessageRequest.class))).thenThrow(new RuntimeException("SQS down"));

        assertDoesNotThrow(() -> service.enqueueExpiration(42L, 60));
    }

    @Test
    @DisplayName("When SQS fails for a refund message, the method does not throw")
    void sqsFailureOnRefundIsSwallowedBecauseTheSweeperCoversIt() {
        when(sqs.sendMessage(any(SendMessageRequest.class))).thenThrow(new RuntimeException("SQS down"));

        assertDoesNotThrow(() -> service.enqueueRefund(42L, 60));
    }

    @Test
    @DisplayName("When SQS fails for a webhook message, the exception propagates for PayPal to retry")
    void sqsFailureOnWebhookPropagatesSoPaypalRetries() {
        when(sqs.sendMessage(any(SendMessageRequest.class))).thenThrow(new RuntimeException("SQS down"));

        assertThrows(RuntimeException.class,
                () -> service.enqueueWebhook(OrderQueueService.WEBHOOK_CAPTURE, "5O190127TN364715T"));
    }
}