package com.ecommerce.FerreViky.repository;

import com.ecommerce.FerreViky.models.Product;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.Optional;

public interface ProductRepository extends JpaRepository<Product, Long>, JpaSpecificationExecutor<Product> {

    // Finds a product by its SKU.
    Optional<Product> findBySku(String sku);

    // Retrieves active products as a page.
    Page<Product> findByActiveTrue(Pageable pageable);

    // Finds a product by its slug.
    Optional<Product> findBySlug(String slug);

    // Checks whether a slug is already in use.
    boolean existsBySlug(String slug);

    // Checks whether an SKU is already in use.
    boolean existsBySku(String sku);

    // Checks whether another product uses the SKU.
    boolean existsBySkuAndIdNot(String sku, Long id);

    // Lists distinct non-empty product platforms.
    @Query("""
            SELECT DISTINCT p.platform
            FROM Product p
            WHERE p.platform IS NOT NULL AND p.platform <> ''
            ORDER BY p.platform
            """)
    List<String> findDistinctPlatforms();

    // Increments a product's view count.
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE Product p SET p.views = p.views + 1 WHERE p.id = :id")
    void incrementViews(@Param("id") Long id);

    // Checks whether a category is assigned to any product.
    boolean existsByCategoryId(Long categoryId);

    // Retrieves the ten most-viewed active products.
    List<Product> findTop10ByActiveTrueOrderByViewsDesc();

    // Retrieves the ten active products with the most reviews.
    List<Product> findTop10ByActiveTrueOrderByTotalReviewsDesc();

    // Retrieves the highest-rated active products meeting the review threshold.
    List<Product> findTop10ByActiveTrueAndTotalReviewsGreaterThanEqualOrderByAverageRatingDescTotalReviewsDesc(
            long minimumReviews);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query("""
        UPDATE Product p SET
            p.totalReviews  = (SELECT COUNT(r) FROM Review r WHERE r.product.id = :id),
            p.averageRating = (SELECT COALESCE(AVG(r.rating), 0) FROM Review r WHERE r.product.id = :id)
        WHERE p.id = :id
        """)
    void refreshReviewStats(@Param("id") Long id);

    // Adds a batch of views to a product's counter.
    @Modifying
    @Transactional
    @Query("UPDATE Product p SET p.views = p.views + :delta WHERE p.id = :id")
    void addViews(@Param("id") Long id, @Param("delta") long delta);
    @Query("""
        SELECT p FROM Product p
        WHERE p.active = true AND p.id <> :id
          AND (p.platform = :platform OR p.category.id = :categoryId OR p.type = :type)
        ORDER BY
            (CASE WHEN p.platform = :platform THEN 3 ELSE 0 END
           + CASE WHEN p.category.id = :categoryId THEN 2 ELSE 0 END
           + CASE WHEN p.type = :type THEN 1 ELSE 0 END) DESC,
            p.views DESC, p.id
        """)
    List<Product> findRelated(@Param("id") Long id,
                              @Param("platform") String platform,
                              @Param("categoryId") Long categoryId,
                              @Param("type") Product.ProductType type,
                              Pageable pageable);
}