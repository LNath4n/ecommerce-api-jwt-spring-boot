package com.ecommerce.FerreViky.mapper.favorite;

import com.ecommerce.FerreViky.dto.dtos.favorite.FavoriteDTO.FavoriteResponse;
import com.ecommerce.FerreViky.models.Favorite;
import com.ecommerce.FerreViky.models.Product;

import java.util.function.Function;

public class FavoriteMapper {

    public static FavoriteResponse toFavoriteResponse(
            Favorite favorite, Function<Product, String> imageUrlResolver) {
        Product product = favorite.getProduct();
        return new FavoriteResponse(
                product.getId(),
                product.getSlug(),
                product.getName(),
                product.getSku(),
                product.getPlatform(),
                product.getSalePrice(),
                imageUrlResolver.apply(product),
                product.getDescription(),
                favorite.getCreatedAt()
        );
    }
}
