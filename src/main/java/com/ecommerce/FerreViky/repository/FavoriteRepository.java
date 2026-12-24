package com.ecommerce.FerreViky.repository;

import com.ecommerce.FerreViky.models.Favorite;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Set;

public interface FavoriteRepository extends JpaRepository<Favorite, Long> {

    @EntityGraph(attributePaths = "product")
    Page<Favorite> findByCustomerIdAndProductActiveTrue(Long customerId, Pageable pageable);

    boolean existsByCustomerIdAndProductId(Long customerId, Long productId);

    @Query("""
            SELECT f.product.id FROM Favorite f
            WHERE f.customer.id = :customerId AND f.product.id IN :productIds
            """)
    Set<Long> findFavoriteProductIds(@Param("customerId") Long customerId,
                                     @Param("productIds") Collection<Long> productIds);

    @Modifying
    @Query("DELETE FROM Favorite f WHERE f.customer.id = :customerId AND f.product.id = :productId")
    int deleteByCustomerAndProduct(@Param("customerId") Long customerId,
                                   @Param("productId") Long productId);

    @Query("SELECT f.product.id FROM Favorite f WHERE f.customer.id = :customerId AND f.product.active = true")
    List<Long> findAllProductIds(@Param("customerId") Long customerId);
}