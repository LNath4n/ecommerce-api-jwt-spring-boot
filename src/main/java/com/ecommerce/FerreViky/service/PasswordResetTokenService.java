package com.ecommerce.FerreViky.service;

import com.ecommerce.FerreViky.exceptions.customer.CustomerExceptions;
import com.ecommerce.FerreViky.models.VerificationToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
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

@Service
public class PasswordResetTokenService {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetTokenService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final DynamoDbTable<VerificationToken> table;
    private final Duration ttl;

    public PasswordResetTokenService(
            DynamoDbEnhancedClient enhancedClient,
            @Value("${app.dynamodb.password-reset-table}") String tableName,
            @Value("${app.password-reset.token-ttl-minutes}") long ttlMinutes) {
        this.table = enhancedClient.table(tableName, TableSchema.fromBean(VerificationToken.class));
        this.ttl = Duration.ofMinutes(ttlMinutes);
    }

    public String create(Long customerId) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String rawToken = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);

        VerificationToken item = new VerificationToken();
        item.setTokenHash(hash(rawToken));
        item.setCustomerId(customerId);
        item.setExpiresAt(Instant.now().plus(ttl).getEpochSecond());
        table.putItem(item);

        log.debug("Password reset token created for customer {}", customerId);
        return rawToken;
    }

    public Long consume(String rawToken) {
        VerificationToken deleted = table.deleteItem(
                Key.builder().partitionValue(hash(rawToken)).build());

        if (deleted == null || deleted.getExpiresAt() < Instant.now().getEpochSecond()) {
            log.warn("Password reset token rejected: not found or expired");
            throw new CustomerExceptions.InvalidVerificationTokenException();
        }
        return deleted.getCustomerId();
    }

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