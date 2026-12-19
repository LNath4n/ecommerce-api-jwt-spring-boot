package com.ecommerce.FerreViky.service;

import com.ecommerce.FerreViky.exceptions.customer.CustomerExceptions.InvalidVerificationTokenException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;

/**
 * Single-use tokens for email verification, stored in the table configured
 * in {@code app.dynamodb.verification-table}. See {@link AbstractTokenService}
 * for how tokens are generated, hashed and consumed.
 */
@Service
public class VerificationTokenService extends AbstractTokenService {

    /**
     * @param client     DynamoDB enhanced client used to access the table
     * @param tableName  table name, from {@code app.dynamodb.verification-table}
     * @param ttlMinutes token validity in minutes, from
     *                   {@code app.verification.token-ttl-minutes}
     */
    public VerificationTokenService(
            DynamoDbEnhancedClient client,
            @Value("${app.dynamodb.verification-table}") String tableName,
            @Value("${app.verification.token-ttl-minutes}") long ttlMinutes) {
        super(client, tableName, ttlMinutes, "Verification",
                InvalidVerificationTokenException::new);
    }
}