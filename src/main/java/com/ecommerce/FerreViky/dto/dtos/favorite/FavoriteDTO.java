package com.ecommerce.FerreViky.dto.dtos.favorite;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public class FavoriteDTO {

    @Schema(description = "Request to add several products to favorites")
    public record BatchAddFavoritesRequest(
            @Schema(description = "Product IDs, oldest first", example = "[2, 5, 9]")
            @NotEmpty(message = "Product IDs are required")
            @Size(max = 100, message = "Maximum 100 products per request")
            List<@NotNull(message = "Product ID cannot be null") Long> productIds
    ) {}

    @Schema(description = "Favorite product of the customer")
    public record FavoriteResponse(
            @Schema(description = "Product ID", example = "2")
            Long productId,

            @Schema(description = "URL-friendly product identifier", example = "steam-gift-card-200-mxn")
            String slug,

            @Schema(description = "Product name", example = "Steam Gift Card $200 MXN")
            String name,

            @Schema(description = "Stock keeping unit", example = "STEAM-MX-200")
            String sku,

            @Schema(description = "Platform the product belongs to", example = "Steam")
            String platform,

            @Schema(description = "Sale price", example = "189.00")
            BigDecimal salePrice,

            @Schema(description = "Product image URL", example = "https://cdn.example.com/products/steam-200.png")
            String imageUrl,

            @Schema(description = "Product description", example = "Digital gift card for the Steam store")
            String description,

            @Schema(description = "Date the product was added to favorites", example = "2026-12-23T22:15:00")
            LocalDateTime addedAt
    ) {}
}