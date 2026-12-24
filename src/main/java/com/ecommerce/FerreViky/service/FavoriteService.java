package com.ecommerce.FerreViky.service;

import com.ecommerce.FerreViky.dto.dtos.favorite.FavoriteDTO.FavoriteResponse;
import com.ecommerce.FerreViky.exceptions.product.ProductExceptions.ProductNotFoundException;
import com.ecommerce.FerreViky.mapper.favorite.FavoriteMapper;
import com.ecommerce.FerreViky.models.Customer;
import com.ecommerce.FerreViky.models.Favorite;
import com.ecommerce.FerreViky.models.Product;
import com.ecommerce.FerreViky.repository.FavoriteRepository;
import com.ecommerce.FerreViky.repository.ProductRepository;
import com.ecommerce.FerreViky.service.storageService.contract.StorageService;
import lombok.AllArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Favorite products of a customer: add, remove and list.
 */
@Service
@AllArgsConstructor
public class FavoriteService {

    private static final Logger log = LoggerFactory.getLogger(FavoriteService.class);
    private static final int MAX_PAGE_SIZE = 50;

    private final FavoriteRepository favoriteRepository;
    private final ProductRepository productRepository;
    private final StorageService storageService;

    /**
     * Adds a product to favorites. Does nothing if it is already there.
     *
     * <p>Not {@code @Transactional} on purpose: {@code save} runs in its own transaction,
     * so a duplicate from a concurrent request can be caught and ignored.</p>
     *
     * @throws ProductNotFoundException if the product does not exist or is inactive
     */
    public void addFavorite(Long productId, Customer customer) {
        Product product = productRepository.findById(productId)
                .filter(Product::getActive)
                .orElseThrow(() -> {
                    log.warn("Product {} not found or inactive", productId);
                    return new ProductNotFoundException(productId);
                });

        if (favoriteRepository.existsByCustomerIdAndProductId(customer.getId(), productId)) {
            log.debug("Product {} is already a favorite of customer {}", productId, customer.getId());
            return;
        }

        Favorite favorite = new Favorite();
        favorite.setCustomer(customer);
        favorite.setProduct(product);
        favorite.setCreatedAt(LocalDateTime.now());

        try {
            favoriteRepository.save(favorite);
            log.debug("Product {} added to favorites of customer {}", productId, customer.getId());
        } catch (DataIntegrityViolationException e) {
            // Most likely another request inserted it between the check and the save.
            if (!favoriteRepository.existsByCustomerIdAndProductId(customer.getId(), productId)) {
                throw e;
            }
            log.debug("Concurrent favorite insert: customer={} product={}", customer.getId(), productId);
        }
    }

    /**
     * Adds several products at once, e.g. the ones saved before logging in.
     * Repeated, unknown, inactive and already favorite products are skipped.
     *
     * <p>{@code saveAll} is all or nothing, so if a concurrent request inserts one of them,
     * the batch is recalculated and retried once.</p>
     */
    public void addFavorites(List<Long> productIds, Customer customer) {
        Set<Long> uniqueIds = new LinkedHashSet<>(productIds);   // keeps the client's order
        try {
            saveMissing(uniqueIds, customer);
        } catch (DataIntegrityViolationException e) {
            log.debug("Concurrent batch insert for customer {}, retrying", customer.getId());
            saveMissing(uniqueIds, customer);
        }
    }

    private void saveMissing(Set<Long> productIds, Customer customer) {
        Set<Long> existing = favoriteRepository.findFavoriteProductIds(customer.getId(), productIds);

        Map<Long, Product> activeProducts = productRepository.findAllById(productIds).stream()
                .filter(Product::getActive)
                .collect(Collectors.toMap(Product::getId, Function.identity()));

        LocalDateTime now = LocalDateTime.now();
        List<Favorite> newFavorites = productIds.stream()
                .filter(id -> !existing.contains(id) && activeProducts.containsKey(id))
                .map(id -> new Favorite(null, customer, activeProducts.get(id), now))
                .toList();

        favoriteRepository.saveAll(newFavorites);
        log.debug("Batch favorites: customer={} received={} added={}",
                customer.getId(), productIds.size(), newFavorites.size());
    }

    /**
     * Removes a product from favorites. Does nothing if it is not there.
     */
    @Transactional
    public void removeFavorite(Long productId, Customer customer) {
        int deleted = favoriteRepository.deleteByCustomerAndProduct(customer.getId(), productId);
        log.debug("Remove favorite: customer={} product={} deleted={}",
                customer.getId(), productId, deleted);
    }

    /**
     * Returns the customer's active favorite products, newest first.
     */
    @Transactional(readOnly = true)
    public Page<FavoriteResponse> getFavorites(Customer customer, int page, int size) {
        PageRequest pageRequest = PageRequest.of(
                Math.max(page, 0),
                Math.min(Math.max(size, 1), MAX_PAGE_SIZE),
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));

        return favoriteRepository
                .findByCustomerIdAndProductActiveTrue(customer.getId(), pageRequest)
                .map(favorite -> FavoriteMapper.toFavoriteResponse(
                        favorite, product -> storageService.getPublicUrl(product.getImageKey())));
    }

    /**
     * Returns the IDs of all the customer's active favorite products.
     *
     * <p>Not paginated: the client uses it to know which products to mark
     * as favorite.</p>
     *
     * @param customer authenticated customer
     * @return product IDs, or an empty list if there are no favorites
     */

    @Transactional(readOnly = true)
    public List<Long> getFavoriteIds(Customer customer) {
        return favoriteRepository.findAllProductIds(customer.getId());
    }
}