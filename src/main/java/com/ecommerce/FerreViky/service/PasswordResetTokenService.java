package com.ecommerce.FerreViky.service;

import com.ecommerce.FerreViky.exceptions.customer.CustomerExceptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;

/**
 * Single-use tokens for password reset, stored in the table configured
 * in {@code app.dynamodb.password-reset-table}. See {@link AbstractTokenService}
 * for how tokens are generated, hashed and consumed.
 */
@Service
public class PasswordResetTokenService extends AbstractTokenService {

    /**
     * @param client     DynamoDB enhanced client used to access the table
     * @param tableName  table name, from {@code app.dynamodb.password-reset-table}
     * @param ttlMinutes token validity in minutes, from
     *                   {@code app.password-reset.token-ttl-minutes}
     */
    public PasswordResetTokenService(
            DynamoDbEnhancedClient client,
            @Value("${app.dynamodb.password-reset-table}") String tableName,
            @Value("${app.password-reset.token-ttl-minutes}") long ttlMinutes) {
        super(client, tableName, ttlMinutes, "Password reset",
                CustomerExceptions.InvalidVerificationTokenException::new);
    }
}