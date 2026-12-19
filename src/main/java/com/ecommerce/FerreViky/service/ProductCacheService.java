package com.ecommerce.FerreViky.service;
import com.ecommerce.FerreViky.dto.dtos.product.ProductDTO.PublicProductResponse;

import lombok.AllArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
@Service
@AllArgsConstructor
public class ProductCacheService {

    public static final String PRODUCTOS = "productos";
    public static final String SLUGS = "productoSlugs";
    private static final Logger log = LoggerFactory.getLogger(ProductCacheService.class);

    private final CacheManager cacheManager;

    public PublicProductResponse get(Long id, Supplier<PublicProductResponse> loader) {
        try {
            PublicProductResponse hit = cache(PRODUCTOS).get(id, PublicProductResponse.class);
            if (hit != null) {
                log.debug("Producto {} encontrado en cache, no se consulta la BD", id);
                return hit;
            }
            log.debug("Producto {} no esta en cache, se consultara la BD", id);
        } catch (RuntimeException e) {
            log.warn("Failed to read product {} from cache: {}", id, e.getMessage());
        }
        PublicProductResponse fresh = loader.get();
        safely("save product " + id, () -> {
            cache(PRODUCTOS).put(id, fresh);
            log.debug("Producto {} guardado en cache", id);
        });
        return fresh;
    }

    public Long getId(String slug, Supplier<Long> loader) {
        try {
            String hit = cache(SLUGS).get(slug, String.class);
            if (hit != null) {
                log.debug("Slug {} encontrado en cache, corresponde al producto {}", slug, hit);
                return Long.valueOf(hit);
            }
            log.debug("Slug {} no esta en cache, se consultara la BD", slug);
        } catch (RuntimeException e) {
            log.warn("Failed to read slug {} from cache: {}", slug, e.getMessage());
        }
        Long id = loader.get();
        safely("save slug " + slug, () -> {
            cache(SLUGS).put(slug, id.toString()); // String: un Long puede regresar como Integer
            log.debug("Slug {} guardado en cache para el producto {}", slug, id);
        });
        return id;
    }

    public void putAfterCommit(PublicProductResponse product) {
        log.debug("Actualizacion en cache del producto {} solicitada", product.id());
        afterCommit("update product " + product.id(), () -> {
            cache(PRODUCTOS).put(product.id(), product);
            log.debug("Producto {} actualizado en cache", product.id());
        });
    }

    public void evictProducts(Collection<Long> ids) {
        List<Long> copy = List.copyOf(ids);
        log.debug("Borrado en cache solicitado para los productos {}", copy);
        afterCommit("evict products " + copy, () -> copy.forEach(id ->
                safely("evict product " + id, () -> {
                    cache(PRODUCTOS).evict(id);
                    log.debug("Producto {} borrado del cache", id);
                })));
    }

    public void evictSlug(String slug) {
        log.debug("Borrado en cache solicitado para el slug {}", slug);
        afterCommit("evict slug " + slug, () -> {
            cache(SLUGS).evict(slug);
            log.debug("Slug {} borrado del cache", slug);
        });
    }

    private Cache cache(String name) {
        return Objects.requireNonNull(cacheManager.getCache(name));
    }

    private void afterCommit(String description, Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            log.debug("No hay transaccion activa, se ejecuta de inmediato: {}", description);
            safely(description, action);
            return;
        }
        log.debug("Hay transaccion activa, queda pendiente del commit: {}", description);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                log.debug("Commit realizado, ejecutando: {}", description);
                safely(description, action);
            }
        });
    }

    private void safely(String description, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            log.warn("Cache operation failed ({}): {}", description, e.getMessage());
        }
    }
}