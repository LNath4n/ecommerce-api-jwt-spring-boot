package com.ecommerce.FerreViky.controller;

import com.ecommerce.FerreViky.dto.dtos.favorite.FavoriteDTO.BatchAddFavoritesRequest;
import com.ecommerce.FerreViky.dto.dtos.favorite.FavoriteDTO.FavoriteResponse;
import com.ecommerce.FerreViky.models.Customer;
import com.ecommerce.FerreViky.service.FavoriteService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.AllArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/favorites")
@AllArgsConstructor
@CrossOrigin("*")
@Tag(name = "Favorites", description = "Operations for the customer's favorite products")
@SecurityRequirement(name = "bearerAuth")
public class FavoriteController {

    private final FavoriteService favoriteService;

    @Operation(summary = "Get favorite products", description = "Newest first. Maximum page size is 50.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Favorites retrieved successfully"),
            @ApiResponse(responseCode = "401", description = "JWT is missing or invalid", content = @Content)
    })
    @GetMapping
    public ResponseEntity<Page<FavoriteResponse>> getFavorites(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal Customer customer) {
        return ResponseEntity.ok(favoriteService.getFavorites(customer, page, size));
    }

    @Operation(summary = "Add a product to favorites",
            description = "If the product is already a favorite, nothing changes.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Product is in favorites"),
            @ApiResponse(responseCode = "401", description = "JWT is missing or invalid", content = @Content),
            @ApiResponse(responseCode = "404", description = "Product does not exist or is inactive",
                    content = @Content)
    })
    @PutMapping("/{productId}")
    public ResponseEntity<Void> addFavorite(
            @PathVariable Long productId,
            @AuthenticationPrincipal Customer customer) {
        favoriteService.addFavorite(productId, customer);
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "Add several products to favorites",
            description = "Repeated, unknown, inactive and already favorite products are skipped.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Favorites merged"),
            @ApiResponse(responseCode = "400", description = "Empty list, null ID or more than 100 IDs",
                    content = @Content),
            @ApiResponse(responseCode = "401", description = "JWT is missing or invalid", content = @Content)
    })
    @PostMapping("/batch")
    public ResponseEntity<Void> addFavorites(
            @Valid @RequestBody BatchAddFavoritesRequest request,
            @AuthenticationPrincipal Customer customer) {
        favoriteService.addFavorites(request.productIds(), customer);
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "Remove a product from favorites",
            description = "If the product is not a favorite, nothing changes.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Product is not in favorites"),
            @ApiResponse(responseCode = "401", description = "JWT is missing or invalid", content = @Content)
    })
    @DeleteMapping("/{productId}")
    public ResponseEntity<Void> removeFavorite(
            @PathVariable Long productId,
            @AuthenticationPrincipal Customer customer) {
        favoriteService.removeFavorite(productId, customer);
        return ResponseEntity.noContent().build();
    }

    @Operation(
            summary = "Get favorite product IDs",
            description = "Returns the IDs of all the customer's active favorite products, without pagination."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "IDs retrieved successfully",
                    content = @Content(array = @ArraySchema(schema = @Schema(type = "integer", format = "int64", example = "2")))),
            @ApiResponse(responseCode = "401", description = "JWT is missing or invalid", content = @Content)
    })
    @GetMapping("/ids")
    public ResponseEntity<List<Long>> getFavoriteIds(@AuthenticationPrincipal Customer customer) {
        return ResponseEntity.ok(favoriteService.getFavoriteIds(customer));
    }
}