package com.ecommerce.FerreViky.mapper.cart;

import com.ecommerce.FerreViky.dto.dtos.cart.CartDTO.CartItemResponse;
import com.ecommerce.FerreViky.dto.dtos.cart.CartDTO.CartResponse;
import com.ecommerce.FerreViky.models.Cart;
import com.ecommerce.FerreViky.models.ItemInCart;
import com.ecommerce.FerreViky.models.Product;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

public class CartMapper {

    public static CartItemResponse toCartItemResponse(
            ItemInCart cartItem, Function<Product, String> imageUrlResolver) {
        Product product = cartItem.getProduct();
        return new CartItemResponse(
                product.getId(),
                product.getSlug(),
                product.getName(),
                product.getSku(),
                product.getPlatform(),
                cartItem.getQuantity(),
                product.getSalePrice(),
                imageUrlResolver.apply(product)
        );
    }

    public static CartResponse toCartResponse(
            Cart cart, Function<Product, String> imageUrlResolver, Map<Long, Integer> stock) {
        List<CartItemResponse> items = cart.getItems().stream()
                .map(cartItem -> toCartItemResponse(cartItem, imageUrlResolver))
                .toList();

        BigDecimal subtotal = items.stream()
                .map(item -> item.salePrice().multiply(BigDecimal.valueOf(item.quantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        List<Long> invalidProductIds = cart.getItems().stream()
                .filter(item -> {
                    Product p = item.getProduct();
                    int available = p.getActive() ? stock.getOrDefault(p.getId(), 0) : 0;
                    return item.getQuantity() > available;
                })
                .map(item -> item.getProduct().getId())
                .toList();

        return new CartResponse(items, cart.getCreatedAt(), subtotal, invalidProductIds);
    }
}