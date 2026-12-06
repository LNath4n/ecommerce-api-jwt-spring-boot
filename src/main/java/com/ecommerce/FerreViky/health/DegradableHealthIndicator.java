package com.ecommerce.FerreViky.health;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;

import java.time.Duration;

public abstract class DegradableHealthIndicator implements HealthIndicator {

    public static final Status DEGRADED = new Status("DEGRADED");
    protected static final Duration TIMEOUT = Duration.ofSeconds(2);
    private static final Logger log = LoggerFactory.getLogger(DegradableHealthIndicator.class);

    protected abstract void check() throws Exception;

    @Override
    public Health health() {
        try {
            check();
            return Health.up().build();
        } catch (Exception e) {
            log.warn("{} health check failed: {}", getClass().getSimpleName(), e.toString());
            return Health.status(DEGRADED).build();
        }
    }
}