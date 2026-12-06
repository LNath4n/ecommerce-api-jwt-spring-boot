package com.ecommerce.FerreViky.health;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

@Component
@RequiredArgsConstructor
public class DynamoHealthIndicator extends DegradableHealthIndicator {

    private final DynamoDbClient client;

    @Value("${app.dynamodb.verification-table}")
    private String table;

    @Override
    protected void check() {
        client.describeTable(r -> r
                .tableName(table)
                .overrideConfiguration(o -> o.apiCallTimeout(TIMEOUT)));
    }
}