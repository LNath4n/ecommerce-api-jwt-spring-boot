package com.ecommerce.FerreViky.service;

import com.ecommerce.FerreViky.models.VerificationToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.function.Supplier;

/**
 * Base class for services that generate and validate single-use tokens
 * (email verification, password reset, etc.), stored in DynamoDB.
 *
 * <p>Tokens are generated from 32 random bytes using {@link SecureRandom}
 * and encoded as URL-safe Base64. The plain-text token is only ever sent
 * to the customer by email; the database stores its SHA-256 hash, so a
 * leak of the table does not expose usable tokens.</p>
 *
 * <p>Each token can be used only once. Consuming a token atomically
 * deletes it from the table, which prevents the same link from being
 * used twice, even by concurrent requests or multiple application
 * instances.</p>
 *
 * <p>Expiration is enforced by this class and does not rely on the
 * DynamoDB TTL feature, which can take hours to remove expired items.</p>
 *
 * <p>Subclasses only provide the configuration that differs between token
 * types: the DynamoDB table, the validity period, a label used in log
 * messages and the exception thrown when a token is rejected. Each
 * subclass should be annotated with {@code @Service} so it can be injected
 * as an independent bean.</p>
 */
public abstract class AbstractTokenService {

    /**
     * Cryptographically secure random generator used to create tokens.
     */
    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * Logger bound to the concrete subclass, so log lines show which
     * service produced them.
     */
    private final Logger log = LoggerFactory.getLogger(getClass());

    /**
     * DynamoDB table where the hashed tokens are stored.
     */
    private final DynamoDbTable<VerificationToken> table;

    /**
     * Time a token remains valid after being created.
     */
    private final Duration ttl;

    /**
     * Human-readable token type, used only in log messages
     * (e.g. "Verification", "Password reset").
     */
    private final String purpose;

    /**
     * Factory for the exception thrown when a token is not found,
     * was already used, or has expired.
     */
    private final Supplier<? extends RuntimeException> invalidTokenException;

    /**
     * Creates the service and binds it to the given table.
     *
     * @param client                DynamoDB enhanced client used to access the table
     * @param tableName             name of the table that stores the hashed tokens
     * @param ttlMinutes            token validity in minutes
     * @param purpose               label used in log messages, e.g. "Password reset"
     * @param invalidTokenException supplier of the exception thrown when a token
     *                              is rejected, e.g. {@code MyException::new}
     */
    protected AbstractTokenService(
            DynamoDbEnhancedClient client,
            String tableName,
            long ttlMinutes,
            String purpose,
            Supplier<? extends RuntimeException> invalidTokenException) {
        this.table = client.table(tableName, TableSchema.fromBean(VerificationToken.class));
        this.ttl = Duration.ofMinutes(ttlMinutes);
        this.purpose = purpose;
        this.invalidTokenException = invalidTokenException;
    }

    /**
     * Generates a new token for the specified customer.
     *
     * <p>The token is built from 32 random bytes encoded as URL-safe Base64
     * without padding. Only its SHA-256 hash is persisted, together with
     * the customer identifier and the expiration time (epoch seconds).</p>
     *
     * <p>The returned plain-text value is not stored anywhere and must be
     * delivered to the customer right away (usually inside an email link).</p>
     *
     * @param customerId identifier of the customer the token is issued for
     * @return the token in plain text, to be included in the email link
     */
    public String create(Long customerId) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String rawToken = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);

        VerificationToken item = new VerificationToken();
        item.setTokenHash(hash(rawToken));
        item.setCustomerId(customerId);
        item.setExpiresAt(Instant.now().plus(ttl).getEpochSecond());
        table.putItem(item);

        log.debug("{} token created for customer {}", purpose, customerId);
        return rawToken;
    }

    /**
     * Validates and consumes a token.
     *
     * <p>The token is hashed and the matching item is deleted from the
     * table in a single atomic operation, so a token can be consumed only
     * once. Because the item is deleted even when it has already expired,
     * expired tokens are also cleaned up as a side effect.</p>
     *
     * <p>Expiration is validated here because the DynamoDB TTL can take
     * hours to remove expired items.</p>
     *
     * @param rawToken token in plain text, as received from the email link
     * @return identifier of the customer the token was issued for
     * @throws RuntimeException the exception provided by the subclass
     *                          (see the {@code invalidTokenException} constructor
     *                          parameter) if the token does not exist, was
     *                          already used, or has expired
     */
    public Long consume(String rawToken) {
        VerificationToken deleted = table.deleteItem(
                Key.builder().partitionValue(hash(rawToken)).build());

        // DynamoDB TTL may take hours to remove items: expiration is validated here.
        if (deleted == null || deleted.getExpiresAt() < Instant.now().getEpochSecond()) {
            log.warn("{} token rejected: not found or expired", purpose);
            throw invalidTokenException.get();
        }
        return deleted.getCustomerId();
    }

    /**
     * Computes the SHA-256 hash of a token, as a lowercase hexadecimal string.
     *
     * <p>This is the value used as the partition key in DynamoDB.</p>
     *
     * @param token token in plain text
     * @return hexadecimal SHA-256 digest of the token
     * @throws IllegalStateException if SHA-256 is not available in the JVM
     *                               (should never happen, as it is mandatory
     *                               in every Java platform implementation)
     */
    private static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}