package com.ecommerce.FerreViky.dto.dtos.checkout;

import com.ecommerce.FerreViky.models.Orders.OrderStatus;
import jakarta.validation.constraints.NotBlank;

import java.time.LocalDateTime;

public class CheckoutDTO {

    public record CheckoutResponse(String orderId, LocalDateTime expiresAt) {}
    public record PaypalOrderRequest(@NotBlank String orderId) {}
    public record ConfirmResponse(Long orderId, OrderStatus status) {}

    public record PayerData(String email, String firstName, String lastName,
                            String postalCode, String phone) {}
}
