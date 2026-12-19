package com.ecommerce.FerreViky.service;

import com.ecommerce.FerreViky.exceptions.customer.CustomerExceptions.InvalidVerificationTokenException;
import org.junit.jupiter.api.DisplayName;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;

@DisplayName("PasswordResetTokenService - Unit tests")
class PasswordResetTokenServiceTest extends AbstractTokenServiceTestBase {

    @Override
    protected AbstractTokenService createService(
            DynamoDbEnhancedClient client, String tableName, long ttlMinutes) {
        return new PasswordResetTokenService(client, tableName, ttlMinutes);
    }

    @Override
    protected Class<? extends RuntimeException> expectedException() {
        return InvalidVerificationTokenException.class;
    }
}