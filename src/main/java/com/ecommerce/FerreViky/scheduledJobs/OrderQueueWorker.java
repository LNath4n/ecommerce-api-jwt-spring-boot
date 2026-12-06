package com.ecommerce.FerreViky.scheduledJobs;

import com.ecommerce.FerreViky.exceptions.order.OrderExceptions.OrderNotFoundException;
import com.ecommerce.FerreViky.service.CheckoutService;
import com.ecommerce.FerreViky.service.OrderQueueService;
import com.ecommerce.FerreViky.service.PaypalWebhookService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;

import java.util.List;

/**
 * Long-polls the order queue and dispatches messages to {@link CheckoutService}.
 *
 * <p>A message is deleted only after its handler returns. If the handler throws, the message
 * becomes visible again after the visibility timeout and, after {@code maxReceiveCount}
 * attempts, SQS moves it to the DLQ. It is a {@link SmartLifecycle} so that on ECS scale-in
 * (SIGTERM) the loop stops cleanly after the in-flight batch.
 */
@Component
public class OrderQueueWorker implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(OrderQueueWorker.class);

    private final SqsClient sqs;
    private final OrderQueueService queue;
    private final CheckoutService checkoutService;
    private final PaypalWebhookService webhookService;
    private final int waitSeconds;

    private volatile boolean running;
    private Thread thread;

    public OrderQueueWorker(SqsClient sqs,
                            OrderQueueService queue,
                            CheckoutService checkoutService,
                            PaypalWebhookService webhookService,
                            @Value("${app.sqs.wait-seconds:20}") int waitSeconds) {
        this.sqs = sqs;
        this.queue = queue;
        this.checkoutService = checkoutService;
        this.webhookService = webhookService;
        this.waitSeconds = waitSeconds;
    }

    @Override
    public void start() {
        running = true;
        thread = new Thread(this::pollLoop, "order-queue-worker");
        thread.start();
        log.info("Order queue worker started");
    }

    @Override
    public void stop() {
        running = false;
        if (thread != null) {
            try {
                // A long poll can last up to waitSeconds; give it time to return
                thread.join((waitSeconds + 10) * 1000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        log.info("Order queue worker stopped");
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void pollLoop() {
        while (running) {
            try {
                List<Message> messages = sqs.receiveMessage(ReceiveMessageRequest.builder()
                        .queueUrl(queue.queueUrl())
                        .maxNumberOfMessages(10)
                        .waitTimeSeconds(waitSeconds)
                        .messageAttributeNames(OrderQueueService.TYPE_ATTRIBUTE)
                        .messageSystemAttributeNames(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT)
                        .build()).messages();

                for (Message m : messages) {
                    process(m);
                }
            } catch (Exception e) {
                // SQS unreachable, bad credentials, etc.: back off and keep the loop alive
                log.error("Error polling the order queue, retrying in 5s", e);
                sleepQuietly(5000);
            }
        }
    }

    private void process(Message m) {
        String type = m.messageAttributes().containsKey(OrderQueueService.TYPE_ATTRIBUTE)
                ? m.messageAttributes().get(OrderQueueService.TYPE_ATTRIBUTE).stringValue()
                : null;
        try {
            log.debug("Processing {} body={} (receive count {})", type, m.body(),
                    m.attributes().get(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT));

            switch (type == null ? "" : type) {
                case OrderQueueService.EXPIRE_ORDER -> forLocalOrder(m, checkoutService::expireOrReconcile);
                case OrderQueueService.REFUND_ORDER -> forLocalOrder(m, checkoutService::refundOrder);
                // OrderNotFound is NOT discarded here: the webhook can arrive before checkout()
                // saved the PayPal id, so the message must be retried after the visibility timeout
                case OrderQueueService.WEBHOOK_APPROVED -> webhookService.processApproved(m.body());
                case OrderQueueService.WEBHOOK_CAPTURE -> webhookService.processCapture(m.body());
                default -> log.warn("Unknown message type '{}' (id {}), discarding", type, m.messageId());
            }
            delete(m);
        } catch (NumberFormatException e) {
            // Retrying cannot fix a malformed body: drop the message
            log.warn("Discarding invalid message {} (type {}): {}", m.messageId(), type, e.toString());
            delete(m);
        } catch (Exception e) {
            // Not deleted: it returns after the visibility timeout and ends up in the DLQ if it keeps failing
            log.error("Message {} (type {}) failed, it will be retried", m.messageId(), type, e);
        }
    }

    /** Runs a handler by local order id; an order that no longer exists is dropped, not retried. */
    private void forLocalOrder(Message m, java.util.function.Consumer<Long> handler) {
        Long orderId = Long.valueOf(m.body());
        try {
            handler.accept(orderId);
        } catch (OrderNotFoundException e) {
            log.warn("Order {} not found, discarding message {}", orderId, m.messageId());
        }
    }

    private void delete(Message m) {
        sqs.deleteMessage(DeleteMessageRequest.builder()
                .queueUrl(queue.queueUrl())
                .receiptHandle(m.receiptHandle())
                .build());
    }

    private void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}