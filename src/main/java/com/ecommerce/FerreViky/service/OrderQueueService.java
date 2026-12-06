package com.ecommerce.FerreViky.service;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.CreateQueueRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueAttributesRequest;
import software.amazon.awssdk.services.sqs.model.MessageAttributeValue;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

import java.util.Map;

/**
 * Producer side of the order queue. One queue carries four message types
 * ({@link #EXPIRE_ORDER}, {@link #REFUND_ORDER} with the local order id as body;
 * {@link #WEBHOOK_APPROVED}, {@link #WEBHOOK_CAPTURE} with the PayPal order id as body).
 *
 * <p>Sending never throws: if SQS is unavailable the error is logged and the
 * {@code OrderExpirationJob} sweeper picks the order up later. Every handler is idempotent,
 * so a message delivered twice (SQS is at-least-once) or a sweeper plus a message on the
 * same order is harmless.
 */
@Service
public class OrderQueueService {

    private static final Logger log = LoggerFactory.getLogger(OrderQueueService.class);

    public static final String TYPE_ATTRIBUTE = "type";
    public static final String EXPIRE_ORDER = "EXPIRE_ORDER";
    public static final String REFUND_ORDER = "REFUND_ORDER";
    /** Body is the PayPal order id (not the local id). */
    public static final String WEBHOOK_APPROVED = "WEBHOOK_APPROVED";
    public static final String WEBHOOK_CAPTURE = "WEBHOOK_CAPTURE";

    /** SQS limit for DelaySeconds. */
    private static final int MAX_DELAY_SECONDS = 900;

    private final SqsClient sqs;
    private final String queueName;
    private final String dlqName;
    private final int maxReceiveCount;
    private final boolean createQueues;

    private volatile String queueUrl;

    public OrderQueueService(
            SqsClient sqs,
            @Value("${app.sqs.queue-name}") String queueName,
            @Value("${app.sqs.dlq-name}") String dlqName,
            @Value("${app.sqs.max-receive-count:5}") int maxReceiveCount,
            @Value("${app.sqs.create-queues:false}") boolean createQueues) {
        this.sqs = sqs;
        this.queueName = queueName;
        this.dlqName = dlqName;
        this.maxReceiveCount = maxReceiveCount;
        this.createQueues = createQueues;
    }

    @PostConstruct
    void init() {
        if (createQueues) {
            // Dev (Floci): create the DLQ and the main queue with its redrive policy.
            String dlqUrl = sqs.createQueue(CreateQueueRequest.builder().queueName(dlqName).build()).queueUrl();
            String dlqArn = sqs.getQueueAttributes(GetQueueAttributesRequest.builder()
                            .queueUrl(dlqUrl)
                            .attributeNames(QueueAttributeName.QUEUE_ARN)
                            .build())
                    .attributes().get(QueueAttributeName.QUEUE_ARN);

            String redrive = "{\"deadLetterTargetArn\":\"" + dlqArn
                    + "\",\"maxReceiveCount\":\"" + maxReceiveCount + "\"}";
            queueUrl = sqs.createQueue(CreateQueueRequest.builder()
                    .queueName(queueName)
                    .attributes(Map.of(
                            QueueAttributeName.REDRIVE_POLICY, redrive,
                            QueueAttributeName.VISIBILITY_TIMEOUT, "60"))
                    .build()).queueUrl();
            log.info("SQS queues ready (created if missing): {} / {}", queueName, dlqName);
        } else {
            // Prod: the queue already exists (created by IaC). Fail fast if it does not.
            queueUrl = sqs.getQueueUrl(b -> b.queueName(queueName)).queueUrl();
            log.info("SQS queue resolved: {}", queueUrl);
        }
    }

    public String queueUrl() {
        return queueUrl;
    }

    /**
     * Schedules the reconciliation/expiration of an order.
     * The delay is capped at 900 s (SQS limit); with {@code orders.expiration.minutes} above 15
     * the message would arrive before the reservation ends, so keep it at 15 or less.
     */
    public void enqueueExpiration(Long orderId, int delaySeconds) {
        if (delaySeconds > MAX_DELAY_SECONDS) {
            log.warn("Delay {}s for order {} exceeds the SQS maximum, capping at {}s",
                    delaySeconds, orderId, MAX_DELAY_SECONDS);
        }
        send(EXPIRE_ORDER, orderId, Math.min(delaySeconds, MAX_DELAY_SECONDS));
    }

    /** Asks a worker to (re)try the refund of a FAILED order. */
    public void enqueueRefund(Long orderId, int delaySeconds) {
        send(REFUND_ORDER, orderId, Math.min(delaySeconds, MAX_DELAY_SECONDS));
    }

    /**
     * Queues a PayPal webhook event ({@link #WEBHOOK_APPROVED} or {@link #WEBHOOK_CAPTURE}).
     * Unlike the other enqueue methods this one THROWS if SQS fails: the webhook controller
     * then answers 500 and PayPal retries, so the event is never lost.
     */
    public void enqueueWebhook(String type, String paypalOrderId) {
        sendOrThrow(type, paypalOrderId, 0);
    }

    private void send(String type, Long orderId, int delaySeconds) {
        try {
            sendOrThrow(type, String.valueOf(orderId), delaySeconds);
        } catch (RuntimeException e) {
            // Not fatal: the sweeper job covers it
            log.error("Could not enqueue {} for order {}, the sweeper job will handle it", type, orderId, e);
        }
    }

    private void sendOrThrow(String type, String body, int delaySeconds) {
        sqs.sendMessage(SendMessageRequest.builder()
                .queueUrl(queueUrl)
                .messageBody(body)
                .delaySeconds(Math.max(delaySeconds, 0))
                .messageAttributes(Map.of(TYPE_ATTRIBUTE, MessageAttributeValue.builder()
                        .dataType("String").stringValue(type).build()))
                .build());
        log.debug("Enqueued {} body={} (delay {}s)", type, body, delaySeconds);
    }
}