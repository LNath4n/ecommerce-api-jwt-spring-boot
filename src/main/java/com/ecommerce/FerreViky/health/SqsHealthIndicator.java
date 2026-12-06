package com.ecommerce.FerreViky.health;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;

@Component
@RequiredArgsConstructor
public class SqsHealthIndicator extends DegradableHealthIndicator {

    private final SqsClient client;

    @Value("${app.sqs.queue-name}")
    private String queueName;

    @Override
    protected void check() {
        client.getQueueUrl(r -> r
                .queueName(queueName)
                .overrideConfiguration(o -> o.apiCallTimeout(TIMEOUT)));
    }
}