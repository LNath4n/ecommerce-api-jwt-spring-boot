package com.ecommerce.FerreViky.health;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class RedisHealthIndicator extends DegradableHealthIndicator {

    private final RedisConnectionFactory factory;

    @Override
    protected void check() {
        try (RedisConnection conn = factory.getConnection()) {
            if (!"PONG".equalsIgnoreCase(conn.ping())) {
                throw new IllegalStateException("Redis ping failed");
            }
        }
    }
}