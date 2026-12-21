package com.ecommerce.FerreViky.configuration;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "orders.reservation")
public record ReservationProperties(Tier low, Tier medium, High high) {

    public record Tier(int maxStock, Duration duration) {}
    public record High(Duration duration) {}

    public Duration durationFor(long availableStock) {
        if (availableStock <= low.maxStock()) return low.duration();
        if (availableStock <= medium.maxStock()) return medium.duration();
        return high.duration();
    }
}