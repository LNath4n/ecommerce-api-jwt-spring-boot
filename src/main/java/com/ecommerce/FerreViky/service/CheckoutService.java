package com.ecommerce.FerreViky.service;

import com.ecommerce.FerreViky.configuration.ReservationProperties;
import com.ecommerce.FerreViky.dto.dtos.checkout.CheckoutDTO.CheckoutResponse;
import com.ecommerce.FerreViky.dto.dtos.checkout.CheckoutDTO.PayerData;
import com.ecommerce.FerreViky.exceptions.cart.CartExceptions.CustomerCartNotFoundException;
import com.ecommerce.FerreViky.exceptions.cart.CartExceptions.EmptyCartException;
import com.ecommerce.FerreViky.exceptions.cart.CartExceptions.QuantityExceededException;
import com.ecommerce.FerreViky.exceptions.order.OrderExceptions.OrderNotFoundException;
import com.ecommerce.FerreViky.exceptions.order.OrderExceptions.OrderNotPayableException;
import com.ecommerce.FerreViky.exceptions.order.OrderExceptions.PaymentNotCompletedException;
import com.ecommerce.FerreViky.exceptions.order.OrderExceptions.PaymentProcessingException;
import com.ecommerce.FerreViky.exceptions.order.OrderExceptions.ReservationExpiredException;
import com.ecommerce.FerreViky.exceptions.product.ProductExceptions.ProductNotFoundException;
import com.ecommerce.FerreViky.models.Cart;
import com.ecommerce.FerreViky.models.ItemInCart;
import com.ecommerce.FerreViky.models.Customer;
import com.ecommerce.FerreViky.models.OrderItem;
import com.ecommerce.FerreViky.models.Orders;
import com.ecommerce.FerreViky.models.Orders.OrderStatus;
import com.ecommerce.FerreViky.models.Product;
import com.ecommerce.FerreViky.models.VirtualCode;
import com.ecommerce.FerreViky.models.VirtualCode.CodeStatus;
import com.ecommerce.FerreViky.repository.CartRepository;
import com.ecommerce.FerreViky.repository.OrdersRepository;
import com.ecommerce.FerreViky.repository.VirtualCodeRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

/**
 * PayPal checkout for virtual-code products.
 *
 * <p>Two public steps: {@link #checkout(Customer)} reserves the codes and creates the
 * PayPal order; {@link #confirmPayment(String, Customer)} captures the payment.
 * {@link #expireOrReconcile(Long)} is called by the SQS worker to resolve stale or
 * ambiguous orders.
 *
 * <p>Inline tags such as {@code // E10} identify the concurrency and failure scenarios
 * (edge cases) that the surrounding code protects against.
 *
 * <p>Locking rules (safe with several app instances):
 * <ol>
 *   <li>To modify an order, lock it first ({@code FOR UPDATE}) and then check its status.
 *       The lock query must be the first read of that order in the transaction, otherwise
 *       Hibernate returns the stale copy it already loaded. As a safety net,
 *       {@link #getOrderForUpdateOrThrow(Long)} also refreshes the entity with a lock.</li>
 *   <li>Lock order is always cart, then order, then codes. A step may skip a level but
 *       never go backwards.</li>
 *   <li>PayPal is never called while holding a lock or inside a transaction.</li>
 * </ol>
 *
 * <p>Requires {@code spring.jpa.open-in-view=false}, so every repository call outside a
 * transaction uses its own persistence context and reads fresh data.
 */
@Service
@RequiredArgsConstructor
public class CheckoutService {

    private static final Logger log = LoggerFactory.getLogger(CheckoutService.class);
    private static final String CURRENCY = "MXN";

    private final CartRepository cartRepository;
    private final OrdersRepository ordersRepository;
    private final VirtualCodeRepository virtualCodeRepository;
    private final PaypalService paypalService;
    private final OrderQueueService orderQueue;
    private final ProductCacheService productCache;
    private final TransactionTemplate tx;

    // Not final, so Lombok leaves it out of the constructor; Spring injects it.
    @PersistenceContext
    private EntityManager em;

    // Replaces orders.expiration.minutes. Decides how long the reservation lasts based on stock
    private final ReservationProperties reservationProperties;

    // CreatePendingOrder returns the order and the duration of its reservation
    private record PendingOrder(Orders order, Duration ttl, LocalDateTime expiresAt) {}

    /** Delay of the SQS message that expires the order (900 in prod, a few seconds in dev). */
    @Value("${app.sqs.expiration-delay-seconds}")
    private int expirationDelaySeconds;

    /**
     * Creates a pending order from the cart, reserves its codes and creates the PayPal order.
     *
     * @param customer authenticated buyer
     * @return the PayPal order id, used by the frontend to open the payment window
     * @throws EmptyCartException        if the cart has no items
     * @throws ProductNotFoundException  if a product in the cart is inactive
     * @throws QuantityExceededException if there are not enough available codes
     * @throws OrderNotPayableException  if a concurrent checkout cancelled this order
     */
    public CheckoutResponse checkout(Customer customer) {

        log.info("Checkout started for customer {}", customer.getId());

        // E5: single transaction, if anything fails it is fully rolled back
        // Besides the order, the duration is returned so it can be used in SQS
        PendingOrder pending = tx.execute(s -> createPendingOrder(customer));
        Orders order = pending.order();
        log.info("Pending order {} created for customer {}, total={} {}",
                order.getId(), customer.getId(), order.getTotalAmount(), CURRENCY);

        String paypalOrderId;
        try {
            // No waiting on PayPal inside the transaction
            paypalOrderId = paypalService.createOrder(
                    order.getTotalAmount(), CURRENCY, "Pedido #" + order.getId(),
                    toPayerData(customer));
            log.info("PayPal order {} created for order {}", paypalOrderId, order.getId());
        } catch (RuntimeException e) {   // E6
            log.error("PayPal createOrder failed for order {}, releasing reservation", order.getId(), e);
            releaseOrder(order.getId());
            throw e;
        }

        // E7: if the server dies before saving the id, the job releases the order
        tx.executeWithoutResult(s -> {
            // LOCK: the order is locked so a concurrent cancel is not overwritten by this save
            Orders o = getOrderForUpdateOrThrow(order.getId());
            // Only the id is saved, the order stays PENDING
            if (o.getStatus() != OrderStatus.PENDING_PAYMENT) {   // E2: another checkout cancelled it
                log.warn("Cannot save PayPal order id {}: order {} is now {}",
                        paypalOrderId, o.getId(), o.getStatus());
                throw new OrderNotPayableException(o.getId(), o.getStatus());
            }
            o.setPaypalOrderId(paypalOrderId);
        });

        // E7: schedule the expiration/reconciliation through SQS.
        // If SQS fails the PayPal order is already valid and saved, so the buyer must not get
        // a 500: the backup job releases the order if it is never paid.
        // The delay is the reservation duration. app.sqs.expiration-delay-seconds
        // works as a cap (900 in prod, a few seconds in dev)
        int delaySeconds = (int) Math.min(pending.ttl().toSeconds(), expirationDelaySeconds);
        try {
            orderQueue.enqueueExpiration(order.getId(), delaySeconds);
        } catch (RuntimeException e) {
            log.error("Could not enqueue expiration for order {}, relying on the backup job",
                    order.getId(), e);
        }

        log.info("Checkout completed for order {} (paypal {})", order.getId(), paypalOrderId);
        return new CheckoutResponse(paypalOrderId, pending.expiresAt()
                .atZone(ZoneId.systemDefault()).toInstant());   // Returned to Angular
    }

    /**
     * Locks the cart, cancels older pending orders and reserves one code per unit.
     * Prices always come from the database.
     *
     * @implNote Must be called inside an active transaction.
     */
    private PendingOrder createPendingOrder(Customer customer) {
        // E2: the cart lock queues the second checkout
        log.debug("Locking cart for customer {}", customer.getId());
        Cart cart = cartRepository.findByCustomerForUpdate(customer)
                .orElseThrow(() -> {
                    log.warn("Checkout failed: no cart found for customer {}", customer.getId());
                    return new CustomerCartNotFoundException(customer.getId());
                });

        if (cart.getItems().isEmpty()) {
            log.warn("Checkout failed: cart is empty for customer {}", customer.getId());
            throw new EmptyCartException();
        }

        // E2: with the cart locked, release the previous pending orders.
        // Only ids are loaded; each order is then read fresh under lock inside cancelPending.
        ordersRepository.findIdsByBuyerAndStatus(customer, OrderStatus.PENDING_PAYMENT)
                .forEach(this::cancelPending);

        Orders order = new Orders();
        order.setBuyer(customer);
        order.setTotalAmount(BigDecimal.ZERO);
        order = ordersRepository.save(order);   // the id is needed to link the codes
        log.debug("Order {} saved, reserving codes for {} cart items", order.getId(), cart.getItems().size());

        // The lowest stock among the cart products defines the order's duration
        long lowestStock = Long.MAX_VALUE;
        // Reserved codes; their expiration is set after going through the whole cart
        List<VirtualCode> reserved = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;

        // E4: fixed order by productId, so simultaneous purchases don't block each other
        List<ItemInCart> items = cart.getItems().stream()
                .sorted(Comparator.comparing(i -> i.getProduct().getId()))
                .toList();
        // One waits for the other and that's it :)

        for (ItemInCart ci : items) {
            Product p = ci.getProduct();
            int qty = ci.getQuantity();

            if (!p.getActive()) {   // E18
                log.warn("Checkout failed: product {} is inactive (order {})", p.getId(), order.getId());
                throw new ProductNotFoundException(p.getId());
            }

            // E3: FOR UPDATE, the second buyer waits for their turn
            List<VirtualCode> codes = virtualCodeRepository.findByProductIdAndStatusForUpdate(
                    p.getId(), CodeStatus.AVAILABLE, PageRequest.of(0, qty));

            // E3, E5: out of stock, roll back all reservations
            if (codes.size() < qty) {
                log.warn("Checkout failed: not enough codes for product {} ({}), available={}, requested={} (order {})",
                        p.getId(), p.getName(), codes.size(), qty, order.getId());
                throw new QuantityExceededException(p.getName(), codes.size(), qty);
            }

            // Counts the available codes BEFORE reserving the ones for this product.
            // It does not lock rows: it only affects the duration, FOR UPDATE is what prevents overselling
            lowestStock = Math.min(lowestStock,
                    virtualCodeRepository.countByProductIdAndStatus(p.getId(), CodeStatus.AVAILABLE));

            for (VirtualCode c : codes) {
                c.setStatus(CodeStatus.RESERVED);
                c.setOrders(order);
                reserved.add(c);
            }

            log.debug("Reserved {} codes of product {} for order {}", codes.size(), p.getId(), order.getId());

            OrderItem oi = new OrderItem();
            oi.setOrders(order);
            oi.setProduct(p);
            oi.setQuantity(qty);
            oi.setUnitPrice(p.getSalePrice());   // E18: price always from the DB
            order.getItems().add(oi);

            total = total.add(p.getSalePrice().multiply(BigDecimal.valueOf(qty)));
        }

        order.setTotalAmount(total);

        // Calculates the duration and applies the same expiration date to all codes
        Duration ttl = reservationProperties.durationFor(lowestStock);
        LocalDateTime expiresAt = LocalDateTime.now().plus(ttl);
        reserved.forEach(c -> c.setExpiresAt(expiresAt));

        // Evicted only after the commit, so nobody re-caches the old data in between
        evictProductsAfterCommit(items.stream()
                .map(i -> i.getProduct().getId())
                .toList());

        log.info("Order {} reserved: {} items, total={} {}, expires at {}",
                order.getId(), items.size(), total, CURRENCY, expiresAt);
        // The duration is returned too
        return new PendingOrder(order, ttl, expiresAt);
    }

    /**
     * Captures the payment after the user approved it in PayPal.
     * Idempotent: calling it twice for the same order never charges twice.
     *
     * @param paypalOrderId id returned by {@link #checkout(Customer)}
     * @param customer      authenticated buyer; must own the order
     * @return the order, {@code PAID} on success
     * @throws OrderNotFoundException       if the order is not found for this buyer
     * @throws OrderNotPayableException     if the order is no longer pending
     * @throws ReservationExpiredException  if the reserved codes were lost before charging
     * @throws PaymentProcessingException   if the capture result is unknown; the job reconciles
     * @throws PaymentNotCompletedException if PayPal did not report a completed capture
     * @throws HttpClientErrorException     if PayPal rejects the payment; the user can retry
     */
    public Orders confirmPayment(String paypalOrderId, Customer customer) {
        log.info("Confirming payment for PayPal order {} (customer {})", paypalOrderId, customer.getId());

        Orders order = ordersRepository
                .findByPaypalOrderIdAndBuyer(paypalOrderId, customer)   // E17: if it is not theirs, 404
                .orElseThrow(() -> {
                    log.warn("Confirm payment: PayPal order {} not found for customer {}",
                            paypalOrderId, customer.getId());
                    return new OrderNotFoundException();
                });

        return confirmOrder(order);
    }

    /**
     * Webhook entry point (CHECKOUT.ORDER.APPROVED): captures the payment when the buyer
     * approved it in PayPal but never came back to the app (closed the tab, lost connection).
     * Same flow and same guarantees as {@link #confirmPayment(String, Customer)}, without a
     * customer because the webhook has no session; the order is found by its PayPal id.
     *
     * @param paypalOrderId PayPal order id sent by the webhook
     * @return the order in its resulting state
     * @throws OrderNotFoundException if no local order has that PayPal id (it can also be a
     *                                webhook that arrived before {@link #checkout(Customer)}
     *                                saved the id, so the caller lets PayPal retry)
     */
    public Orders confirmFromWebhook(String paypalOrderId) {
        log.info("Webhook confirm for PayPal order {}", paypalOrderId);
        Orders order = ordersRepository.findByPaypalOrderId(paypalOrderId)
                .orElseThrow(() -> {
                    log.warn("Webhook confirm: PayPal order {} not found", paypalOrderId);
                    return new OrderNotFoundException();
                });
        return confirmOrder(order);
    }

    /**
     * Webhook entry point (capture completed, denied, etc.): lets the reconciliation logic
     * decide from the real PayPal state. Completes the order if PayPal charged it,
     * otherwise releases it. See {@link #expireOrReconcile(Long)}.
     *
     * @param paypalOrderId PayPal order id sent by the webhook
     * @throws OrderNotFoundException if no local order has that PayPal id
     */
    public void reconcileFromWebhook(String paypalOrderId) {
        log.info("Webhook reconcile for PayPal order {}", paypalOrderId);
        Orders order = ordersRepository.findByPaypalOrderId(paypalOrderId)
                .orElseThrow(() -> {
                    log.warn("Webhook reconcile: PayPal order {} not found", paypalOrderId);
                    return new OrderNotFoundException();
                });
        expireOrReconcile(order.getId());
    }

    /** Shared capture flow for the buyer's confirm call and the webhook. */
    private Orders confirmOrder(Orders order) {
        String paypalOrderId = order.getPaypalOrderId();

        if (order.getStatus() == OrderStatus.PAID
                || order.getStatus() == OrderStatus.REFUNDED) {   // E1: idempotent
            log.info("Order {} is already {}, returning without charging again",
                    order.getId(), order.getStatus());
            return order;
        }

        if (order.getStatus() != OrderStatus.PENDING_PAYMENT) {   // E8: the job already cancelled it, 409
            log.warn("Confirm payment rejected: order {} is {}", order.getId(), order.getStatus());
            throw new OrderNotPayableException(order.getId(), order.getStatus());
        }

        // E9, Important 1: before charging, verify the reservation is still alive
        Boolean reservationOk = tx.execute(s -> hasValidReservation(order.getId()));
        if (!Boolean.TRUE.equals(reservationOk)) {
            log.warn("Reservation no longer valid for order {}, releasing it before charging", order.getId());
            releaseOrder(order.getId());   // no-op if it is no longer pending

            // another request may have just finished the purchase
            Orders current = getOrderOrThrow(order.getId());
            if (current.getStatus() == OrderStatus.PAID) {
                return current;
            }
            throw new ReservationExpiredException(order.getId());
        }

        JsonNode res;
        try {
            log.info("Capturing PayPal payment for order {} (paypal {})", order.getId(), paypalOrderId);
            // E1: fixed requestId per order, a retry does not charge twice
            res = paypalService.captureOrder(paypalOrderId, "capture-order-" + order.getId());
            // This is where the charge happens
            log.info("PayPal capture call succeeded for order {}", order.getId());
        } catch (HttpClientErrorException.UnprocessableEntity e) {
            if (e.getResponseBodyAsString().contains("ORDER_ALREADY_CAPTURED")) {   // E12
                log.info("Order {} was already captured in PayPal, waiting for the other request to finish",
                        order.getId());
                return waitForOutcome(order.getId());
            }
            log.warn("PayPal rejected capture for order {} ({}): {}",
                    order.getId(), e.getStatusCode(), e.getResponseBodyAsString());
            throw e;
        } catch (HttpClientErrorException e) {   // E11: definitive rejection, nothing was charged
            log.warn("PayPal rejected capture for order {} ({}): {}",
                    order.getId(), e.getStatusCode(), e.getResponseBodyAsString());
            throw e;
        } catch (RestClientException e) {
            // E10: timeout or 5xx, we do NOT know whether PayPal charged. Nothing is released,
            // the order stays PENDING_PAYMENT so the job can reconcile it
            log.warn("Capture ambiguous for order {}, left PENDING for reconciliation",
                    order.getId(), e);
            throw new PaymentProcessingException(order.getId());
        }

        return settleCapture(order.getId(), res);
    }

    /**
     * Turns a completed PayPal payment into {@code PAID}, or into {@code FAILED} plus an
     * immediate refund if the order cannot be fulfilled. Used by
     * {@link #confirmPayment(String, Customer)} and by the reconciliation job.
     *
     * @param orderId local order id
     * @param res     PayPal JSON response (capture or order) with the payment
     * @return the order in its final state
     * @throws PaymentNotCompletedException if the capture is not {@code COMPLETED}
     */
    private Orders settleCapture(Long orderId, JsonNode res) {
        log.debug("Settling capture for order {}", orderId);
        JsonNode capture = res.at("/purchase_units/0/payments/captures/0");
        String captureId = capture.path("id").asText(null);

        // E14: must be COMPLETED and the id must exist, otherwise no product is delivered
        if (!"COMPLETED".equals(res.path("status").asText())
                || captureId == null
                || !"COMPLETED".equals(capture.path("status").asText())) {
            log.warn("Capture for order {} is not completed: orderStatus={}, captureId={}, captureStatus={}",
                    orderId, res.path("status").asText(), captureId, capture.path("status").asText());
            throw new PaymentNotCompletedException();
        }

        // E13: what PayPal actually charged
        BigDecimal captured = new BigDecimal(capture.at("/amount/value").asText());
        String currency = capture.at("/amount/currency_code").asText();
        log.info("Order {} captured in PayPal: capture={}, amount={} {}", orderId, captureId, captured, currency);

        // E7: the captureId is saved first, so a refund is always possible.
        // LOCK: only the order is locked here, and its buyer is returned for the next step.
        Customer buyer = tx.execute(s -> {
            Orders o = getOrderForUpdateOrThrow(orderId);
            o.setPaypalCaptureId(captureId);
            log.debug("Capture id {} saved for order {}", captureId, orderId);
            return o.getBuyer();
        });

        // Defense 2: wrong amount/currency or lost reservation => charged without product => FAILED
        tx.executeWithoutResult(s -> {
            // LOCK ORDER: cart first, then order, same as createPendingOrder (avoids deadlocks).
            // The cart query must come first so the order is read fresh under its lock.
            // Already charged, so a missing cart must not make this fail.
            Optional<Cart> cart = cartRepository.findByCustomerForUpdate(buyer);
            Orders o = getOrderForUpdateOrThrow(orderId);

            // E1: another request (or the webhook) already resolved it
            if (o.getStatus() == OrderStatus.PAID || o.getStatus() == OrderStatus.REFUNDED) {
                log.info("Order {} already resolved as {}, nothing to do", o.getId(), o.getStatus());
                return;
            }

            // E13: compareTo so that 100.0 equals 100.00
            boolean amountOk = CURRENCY.equals(currency)
                    && captured.compareTo(o.getTotalAmount()) == 0;
            log.debug("Order {}: captured={} {}, expected={} {}, amountOk={}",
                    o.getId(), captured, currency, o.getTotalAmount(), CURRENCY, amountOk);

            // E9, E13: charged but cannot be fulfilled => FAILED
            if (!amountOk || !hasValidReservation(o.getId())) {
                log.error("Order {} charged (paypal {}) but cannot be fulfilled. amountOk={}",
                        o.getId(), o.getPaypalOrderId(), amountOk);
                freeReservedCodes(o.getId());
                o.setStatus(OrderStatus.FAILED);
                return;
            }

            o.setStatus(OrderStatus.PAID);

            LocalDateTime now = LocalDateTime.now();
            int soldCount = 0;
            for (VirtualCode c : virtualCodeRepository.findByOrdersId(o.getId())) {
                c.setStatus(CodeStatus.SOLD);
                c.setSoldAt(now);
                c.setExpiresAt(null);
                soldCount++;
            }
            log.info("Order {} marked PAID, {} codes sold", o.getId(), soldCount);

            cart.ifPresent(c -> c.getItems().clear());
        });

        Orders result = getOrderOrThrow(orderId);
        if (result.getStatus() == OrderStatus.FAILED) {   // E9, E13: immediate refund
            log.warn("Order {} is FAILED after capture, starting immediate refund", orderId);
            refundOrder(orderId);
            result = getOrderOrThrow(orderId);
            if (result.getStatus() == OrderStatus.FAILED) {   // E15: refund failed, retry via queue
                // The buyer was already charged: an SQS failure here must not turn into an error
                // response. Logged as error so it triggers an alert (this is money).
                try {
                    orderQueue.enqueueRefund(orderId, 60);
                } catch (RuntimeException e) {
                    log.error("CHARGED ORDER {} IS FAILED and the refund retry could not be enqueued, "
                            + "manual or backup-job refund needed", orderId, e);
                }
            }
        }
        log.info("Order {} settled with final status {}", orderId, result.getStatus());
        return result;
    }

    /**
     * Job and webhook entry point: reconciles a pending or cancelled order with PayPal.
     * Captures it if approved, settles it if charged (refunding if it was cancelled),
     * and releases a pending order that has no charge.
     * @param orderId local order id
     */
    public void expireOrReconcile(Long orderId) {
        // No lock on purpose: the final decision is re-checked under lock
        log.debug("Reconcile check for order {}", orderId);
        Orders o = getOrderOrThrow(orderId);
        boolean pending = o.getStatus() == OrderStatus.PENDING_PAYMENT;
        // A cancelled order can still be charged (capture that finished late)
        boolean cancelled = o.getStatus() == OrderStatus.CANCELLED;

        if (!pending && !cancelled) {
            log.debug("Order {} is {}, nothing to reconcile", orderId, o.getStatus());
            return;
        }

        if (o.getPaypalOrderId() != null) {
            JsonNode res;
            try {
                res = paypalService.getOrder(o.getPaypalOrderId());
            } catch (RuntimeException e) {
                log.warn("Cannot verify order {} with PayPal, will retry", orderId, e);
                if (cancelled) throw e;   // let SQS retry it, the job won't see it
                return;
            }

            // approved by the buyer but not captured yet
            if ("APPROVED".equals(res.path("status").asText())) {
                if (!pending) return;            // cancelled: never capture
                try {
                    confirmOrder(o);             // same requestId, no double charge
                } catch (HttpClientErrorException e) {
                    if (e.getStatusCode().value() == 429) throw e;   // retry later
                    releaseOrder(orderId);       // PayPal rejected the charge
                }
                return;
            }

            if ("COMPLETED".equals(res.path("status").asText())) {
                String capture = res.at("/purchase_units/0/payments/captures/0/status").asText();
                boolean rejected = "DECLINED".equals(capture) || "FAILED".equals(capture);

                if (!rejected) {
                    log.warn("Order {} was captured in PayPal but is {}, settling", orderId, o.getStatus());
                    settleCapture(orderId, res);
                    return;
                }
            }
        }

        if (pending) {
            log.info("Order {} has no charge in PayPal, releasing it", orderId);
            releaseOrder(orderId);
        }
    }

    /**
     * Checks that the order is still pending and all its codes are still reserved.
     *
     * @implNote Must be called inside an active transaction.
     */
    private boolean hasValidReservation(Long orderId) {   // E9
        Orders o = getOrderOrThrow(orderId);
        if (o.getStatus() != OrderStatus.PENDING_PAYMENT) {
            log.debug("Reservation check: order {} is {}, not PENDING_PAYMENT", orderId, o.getStatus());
            return false;
        }

        int expected = o.getItems().stream().mapToInt(OrderItem::getQuantity).sum();
        List<VirtualCode> codes = virtualCodeRepository.findByOrdersId(orderId);

        boolean valid = codes.size() == expected
                && codes.stream().allMatch(c -> c.getStatus() == CodeStatus.RESERVED);
        if (!valid) {
            log.warn("Invalid reservation for order {}: expected {} codes, found {}",
                    orderId, expected, codes.size());
        }
        return valid;
    }

    /**
     * Cancels a pending order on behalf of its owner and releases its codes.
     * Orders that are not pending (for example, already paid) are left untouched.
     *
     * @param paypalOrderId PayPal order id
     * @param customer      authenticated buyer; must own the order
     * @throws OrderNotFoundException if the order is not found for this buyer
     */
    public void cancelOrder(String paypalOrderId, Customer customer) {
        log.info("Customer {} requested cancellation of PayPal order {}", customer.getId(), paypalOrderId);
        Orders order = ordersRepository.findByPaypalOrderIdAndBuyer(paypalOrderId, customer)   // E17
                .orElseThrow(() -> {
                    log.warn("Cancel order: PayPal order {} not found for customer {}",
                            paypalOrderId, customer.getId());
                    return new OrderNotFoundException();
                });
        releaseOrder(order.getId());   // E16
    }

    /** Cancels a pending order and releases its codes in its own transaction. */
    public void releaseOrder(Long orderId) {
        tx.executeWithoutResult(s -> cancelPending(orderId));
    }

    /**
     * Refunds the capture of a {@code FAILED} order and marks it {@code REFUNDED}.
     * Failures are logged and the order stays {@code FAILED}, so the job can retry.
     *
     * @param orderId local order id
     */
    public void refundOrder(Long orderId) {
        // No lock on purpose: PayPal must never be called while holding a lock.
        // Duplicate refunds are prevented by the fixed requestId below.
        Orders o = getOrderOrThrow(orderId);
        // E15: only refunds FAILED orders that have a captureId
        if (o.getStatus() != OrderStatus.FAILED || o.getPaypalCaptureId() == null) {
            log.debug("Refund skipped for order {}: status={}, hasCaptureId={}",
                    orderId, o.getStatus(), o.getPaypalCaptureId() != null);
            return;
        }

        try {
            // E15: fixed requestId per order, if retried PayPal does not duplicate the refund
            log.info("Refunding capture {} for order {}", o.getPaypalCaptureId(), orderId);
            String status = paypalService.refundCapture(o.getPaypalCaptureId(), "refund-order-" + orderId);
            log.info("PayPal refund for order {} returned status {}", orderId, status);

            if ("COMPLETED".equals(status) || "PENDING".equals(status)) {
                markRefunded(orderId);
            } else {
                log.warn("Unexpected refund status {} for order {}, it stays FAILED", status, orderId);
            }
        } catch (HttpClientErrorException.UnprocessableEntity e) {
            if (e.getResponseBodyAsString().contains("CAPTURE_FULLY_REFUNDED")) {
                log.info("Capture of order {} was already fully refunded in PayPal", orderId);
                markRefunded(orderId);   // E15: already refunded
            } else {
                log.error("Refund rejected for order {}: {}", orderId, e.getResponseBodyAsString());
            }
        } catch (RuntimeException e) {
            // E15: stays FAILED and the job retries it
            log.error("Refund failed for order {}, will retry", orderId, e);
        }
    }

    /**
     * Sets the order status to {@code REFUNDED} in its own transaction.
     * Only a {@code FAILED} order changes, so a state set by someone else is never overwritten.
     */
    private void markRefunded(Long orderId) {
        tx.executeWithoutResult(s -> {
            Orders o = getOrderForUpdateOrThrow(orderId);
            if (o.getStatus() == OrderStatus.FAILED) {
                o.setStatus(OrderStatus.REFUNDED);
                log.info("Order {} marked REFUNDED", orderId);
            } else {
                log.warn("Order {} not marked REFUNDED because its status is {}", orderId, o.getStatus());
            }
        });
    }

    /**
     * Returns the order's {@code RESERVED} codes to {@code AVAILABLE}.
     *
     * @implNote Must be called inside an active transaction, with the order already locked.
     */
    private void freeReservedCodes(Long orderId) {
        int released = 0;
        Set<Long> productIds = new HashSet<>();   // no duplicates
        for (VirtualCode c : virtualCodeRepository.findByOrdersId(orderId)) {
            if (c.getStatus() == CodeStatus.RESERVED) {
                c.setStatus(CodeStatus.AVAILABLE);
                c.setOrders(null);
                c.setExpiresAt(null);
                productIds.add(c.getProduct().getId());
                released++;
            }
        }
        evictProductsAfterCommit(productIds);
        log.debug("Released {} reserved codes of order {}", released, orderId);
    }

    /**
     * Evicts the products from the cache only after the surrounding transaction commits,
     * so no other request can re-cache the old data in between. On rollback nothing is
     * evicted (nothing changed). Outside a transaction it evicts immediately.
     */
    private void evictProductsAfterCommit(Collection<Long> productIds) {
        if (productIds.isEmpty()) return;
        List<Long> ids = List.copyOf(productIds);

        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            productCache.evictProducts(ids);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    productCache.evictProducts(ids);
                } catch (RuntimeException e) {
                    // the data is already committed, a cache failure must not fail the request
                    log.warn("Cache eviction failed for products {}", ids, e);
                }
            }
        });
    }

    /**
     * Marks a pending order as {@code CANCELLED} and releases its codes.
     * No-op if the order is not {@code PENDING_PAYMENT}.
     *
     * @implNote Must be called inside an active transaction.
     */
    private void cancelPending(Long orderId) {
        // LOCK: a second instance waits here, then sees CANCELLED and exits, so the codes
        // are never released twice (they could already belong to another buyer).
        Orders o = getOrderForUpdateOrThrow(orderId);
        if (o.getStatus() != OrderStatus.PENDING_PAYMENT) {   // E16: do not touch paid orders
            log.debug("Cancel skipped for order {}: status is {}", orderId, o.getStatus());
            return;
        }

        freeReservedCodes(orderId);
        o.setStatus(OrderStatus.CANCELLED);
        log.info("Order {} cancelled and its reserved codes released", orderId);
    }

    /**
     * Waits for a concurrent request to finish processing the same order
     * (5 checks, 400 ms apart).
     *
     * @return the order once it leaves {@code PENDING_PAYMENT}
     * @throws PaymentProcessingException if it is still pending after all checks
     */
    private Orders waitForOutcome(Long orderId) {   // E1, E12
        // Waits 5 times, 400 ms apart, for it to stop being PENDING; if it doesn't change, throws
        for (int i = 0; i < 5; i++) {
            Orders o = getOrderOrThrow(orderId);
            if (o.getStatus() != OrderStatus.PENDING_PAYMENT) {
                log.debug("Order {} left PENDING_PAYMENT after {} waits, now {}", orderId, i, o.getStatus());
                return o;
            }
            log.debug("Order {} still pending (check {}/5), waiting", orderId, i + 1);
            try {
                Thread.sleep(400);
            } catch (InterruptedException ie) {
                log.warn("Interrupted while waiting for the outcome of order {}", orderId);
                Thread.currentThread().interrupt();
                break;
            }
        }
        log.warn("Order {} is still PENDING_PAYMENT after waiting, leaving it for reconciliation", orderId);
        throw new PaymentProcessingException(orderId);
    }

    private Orders getOrderOrThrow(Long orderId) {
        return ordersRepository.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));
    }

    /**
     * Loads the order with {@code SELECT ... FOR UPDATE}.
     *
     * <p>If the entity was already in the persistence context, Hibernate returns that stale
     * copy even though the locking query read the fresh row. The refresh with a lock forces
     * a re-read (with a lock on purpose: under MySQL REPEATABLE READ a plain SELECT would
     * read the transaction snapshot). It is a cheap extra SELECT when the entity is new.
     *
     * @implNote Must be called inside an active transaction.
     */
    private Orders getOrderForUpdateOrThrow(Long orderId) {
        Orders o = ordersRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));
        em.refresh(o, LockModeType.PESSIMISTIC_WRITE);
        return o;
    }

    /**
     * Builds the payer data used to prefill the PayPal checkout form.
     *
     * <p>The customer's name is stored in a single field, so it is split with a heuristic:
     * with 2 or 3 words the first one is the given name; with 4 or more, the first two are.
     * The remaining words are the surname. A missing or single-word name is not sent.
     *
     * <p>The phone is sent only if it has exactly 10 digits. The postal code is always
     * {@code null} because {@link Customer} does not store it.
     *
     * @param customer authenticated buyer
     * @return the payer data; fields that cannot be prefilled are {@code null}, except the email,
     *         which is passed as stored
     */
    private PayerData toPayerData(Customer customer) {
        String firstName = null;
        String lastName = null;

        if (customer.getName() != null) {
            String[] parts = customer.getName().trim().split("\\s+");
            if (parts.length >= 2) {
                // 2 or 3 words: 1 given name. 4 or more: 2 given names
                int names = parts.length >= 4 ? 2 : 1;
                firstName = String.join(" ", Arrays.copyOfRange(parts, 0, names));
                lastName = String.join(" ", Arrays.copyOfRange(parts, names, parts.length));
            }
        }

        // Sent only if exactly 10 digits, so PayPal does not reject the order
        String phone = customer.getPhone() != null && customer.getPhone().matches("\\d{10}")
                ? customer.getPhone()
                : null;

        return new PayerData(
                customer.getEmail(), firstName, lastName, null, phone);
    }
}