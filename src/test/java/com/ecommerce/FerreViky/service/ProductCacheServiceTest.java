package com.ecommerce.FerreViky.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.ecommerce.FerreViky.dto.dtos.product.ProductDTO.PublicProductResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

@ExtendWith(MockitoExtension.class)
@DisplayName("ProductCacheService - Unit tests")
class ProductCacheServiceTest {

    @Mock
    private CacheManager cacheManager;
    @Mock
    private Cache productsCache;
    @Mock
    private Cache slugsCache;

    private ProductCacheService service;

    @BeforeEach
    void setUp() {
        lenient().when(cacheManager.getCache(ProductCacheService.PRODUCTOS)).thenReturn(productsCache);
        lenient().when(cacheManager.getCache(ProductCacheService.SLUGS)).thenReturn(slugsCache);
        service = new ProductCacheService(cacheManager);
    }

    @AfterEach
    void cleanTransaction() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    //  get

    @Test
    @DisplayName("When the product is in cache, it returns it without calling the loader")
    void get_hit_returnsCachedWithoutLoader() {
        // Arrange
        PublicProductResponse cached = fakeResponse(1L);
        when(productsCache.get(1L, PublicProductResponse.class)).thenReturn(cached);
        AtomicInteger loaderCalls = new AtomicInteger();

        // Act
        PublicProductResponse result = service.get(1L, () -> {
            loaderCalls.incrementAndGet();
            return fakeResponse(1L);
        });

        // Assert
        assertSame(cached, result);
        assertEquals(0, loaderCalls.get());
        verify(productsCache, never()).put(any(), any());
    }

    @Test
    @DisplayName("When the product is not in cache, it loads it from the loader and stores it")
    void get_miss_loadsAndStores() {
        // Arrange
        PublicProductResponse fresh = fakeResponse(1L);
        when(productsCache.get(1L, PublicProductResponse.class)).thenReturn(null);

        // Act
        PublicProductResponse result = service.get(1L, () -> fresh);

        // Assert
        assertSame(fresh, result);
        verify(productsCache).put(1L, fresh);
    }

    @Test
    @DisplayName("When reading from the cache fails, it falls back to the loader")
    void get_cacheReadFails_fallsBackToLoader() {
        // Arrange
        PublicProductResponse fresh = fakeResponse(1L);
        when(productsCache.get(1L, PublicProductResponse.class))
                .thenThrow(new RuntimeException("redis down"));

        // Act
        PublicProductResponse result = assertDoesNotThrow(() -> service.get(1L, () -> fresh));

        // Assert
        assertSame(fresh, result);
    }

    @Test
    @DisplayName("When writing to the cache fails, it still returns the loaded product")
    void get_cacheWriteFails_stillReturnsProduct() {
        // Arrange
        PublicProductResponse fresh = fakeResponse(1L);
        when(productsCache.get(1L, PublicProductResponse.class)).thenReturn(null);
        doThrow(new RuntimeException("redis down")).when(productsCache).put(1L, fresh);

        // Act
        PublicProductResponse result = assertDoesNotThrow(() -> service.get(1L, () -> fresh));

        // Assert
        assertSame(fresh, result);
    }

    @Test
    @DisplayName("When the products cache does not exist, it still returns the loaded product")
    void get_cacheMissing_stillReturnsProduct() {
        // Arrange
        PublicProductResponse fresh = fakeResponse(1L);
        when(cacheManager.getCache(ProductCacheService.PRODUCTOS)).thenReturn(null);

        // Act
        PublicProductResponse result = assertDoesNotThrow(() -> service.get(1L, () -> fresh));

        // Assert
        assertSame(fresh, result);
    }

    //  getId

    @Test
    @DisplayName("When the slug is in cache, it returns the id as Long without calling the loader")
    void getId_hit_returnsLongWithoutLoader() {
        // Arrange
        when(slugsCache.get("martillo", String.class)).thenReturn("5");
        AtomicInteger loaderCalls = new AtomicInteger();

        // Act
        Long result = service.getId("martillo", () -> {
            loaderCalls.incrementAndGet();
            return 99L;
        });

        // Assert
        assertEquals(5L, result);
        assertEquals(0, loaderCalls.get());
    }

    @Test
    @DisplayName("When the slug is not in cache, it loads the id and stores it as a String")
    void getId_miss_loadsAndStoresAsString() {
        // Arrange
        when(slugsCache.get("martillo", String.class)).thenReturn(null);

        // Act
        Long result = service.getId("martillo", () -> 5L);

        // Assert
        assertEquals(5L, result);
        verify(slugsCache).put("martillo", "5");   // String: un Long puede regresar como Integer
    }

    @Test
    @DisplayName("When reading the slug from the cache fails, it falls back to the loader")
    void getId_cacheReadFails_fallsBackToLoader() {
        // Arrange
        when(slugsCache.get("martillo", String.class)).thenThrow(new RuntimeException("redis down"));

        // Act
        Long result = assertDoesNotThrow(() -> service.getId("martillo", () -> 5L));

        // Assert
        assertEquals(5L, result);
    }

    @Test
    @DisplayName("When writing the slug to the cache fails, it still returns the id")
    void getId_cacheWriteFails_stillReturnsId() {
        // Arrange
        when(slugsCache.get("martillo", String.class)).thenReturn(null);
        doThrow(new RuntimeException("redis down")).when(slugsCache).put("martillo", "5");

        // Act
        Long result = assertDoesNotThrow(() -> service.getId("martillo", () -> 5L));

        // Assert
        assertEquals(5L, result);
    }

    //  sin transacción activa: se ejecuta de inmediato

    @Test
    @DisplayName("When there is no active transaction, putAfterCommit updates the cache immediately")
    void putAfterCommit_noTransaction_putsImmediately() {
        // Arrange
        PublicProductResponse product = fakeResponse(1L);

        // Act
        service.putAfterCommit(product);

        // Assert
        verify(productsCache).put(1L, product);
    }

    @Test
    @DisplayName("When there is no active transaction, evictProducts evicts every id immediately")
    void evictProducts_noTransaction_evictsImmediately() {
        // Act
        service.evictProducts(List.of(1L, 2L));

        // Assert
        verify(productsCache).evict(1L);
        verify(productsCache).evict(2L);
    }

    @Test
    @DisplayName("When there is no active transaction, evictSlug evicts the slug immediately")
    void evictSlug_noTransaction_evictsImmediately() {
        // Act
        service.evictSlug("martillo");

        // Assert
        verify(slugsCache).evict("martillo");
    }

    //  con transacción activa: espera al commit

    @Test
    @DisplayName("When there is an active transaction, evictProducts waits for the commit before touching the cache")
    void evictProducts_inTransaction_evictsOnlyAfterCommit() {
        // Arrange
        TransactionSynchronizationManager.initSynchronization();

        // Act + Assert
        service.evictProducts(List.of(1L, 2L));
        verifyNoInteractions(productsCache);        // todavía no hay commit

        commit();
        verify(productsCache).evict(1L);
        verify(productsCache).evict(2L);
    }

    @Test
    @DisplayName("When there is an active transaction, putAfterCommit waits for the commit before touching the cache")
    void putAfterCommit_inTransaction_putsOnlyAfterCommit() {
        // Arrange
        PublicProductResponse product = fakeResponse(1L);
        TransactionSynchronizationManager.initSynchronization();

        // Act + Assert
        service.putAfterCommit(product);
        verifyNoInteractions(productsCache);

        commit();
        verify(productsCache).put(1L, product);
    }

    @Test
    @DisplayName("When there is an active transaction, evictSlug waits for the commit before touching the cache")
    void evictSlug_inTransaction_evictsOnlyAfterCommit() {
        // Arrange
        TransactionSynchronizationManager.initSynchronization();

        // Act + Assert
        service.evictSlug("martillo");
        verifyNoInteractions(slugsCache);

        commit();
        verify(slugsCache).evict("martillo");
    }

    @Test
    @DisplayName("When the transaction rolls back (no commit), the cache is never touched")
    void evictProducts_rollback_neverTouchesCache() {
        // Arrange
        TransactionSynchronizationManager.initSynchronization();

        // Act: se registra la acción pero la transacción termina en rollback (nunca llega afterCommit)
        service.evictProducts(List.of(1L, 2L));
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        // Assert
        verifyNoInteractions(productsCache);
    }

    @Test
    @DisplayName("When evicting one product fails, the remaining products are still evicted")
    void evictProducts_oneFails_othersStillEvicted() {
        // Arrange
        doThrow(new RuntimeException("redis down")).when(productsCache).evict(1L);

        // Act
        assertDoesNotThrow(() -> service.evictProducts(List.of(1L, 2L, 3L)));

        // Assert
        verify(productsCache).evict(2L);
        verify(productsCache).evict(3L);
    }

    @Test
    @DisplayName("When the caller modifies the id list after calling evictProducts, the original ids are still evicted")
    void evictProducts_copiesTheList() {
        // Arrange
        List<Long> ids = new ArrayList<>(List.of(1L, 2L));
        TransactionSynchronizationManager.initSynchronization();
        service.evictProducts(ids);

        // Act: la lista original cambia antes del commit
        ids.clear();
        commit();

        // Assert
        verify(productsCache).evict(1L);
        verify(productsCache).evict(2L);
    }

    //  helpers

    /** Simula commit */
    private void commit() {
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(TransactionSynchronization::afterCommit);
    }

    private PublicProductResponse fakeResponse(Long id) {
        PublicProductResponse response = mock(PublicProductResponse.class);
        lenient().when(response.id()).thenReturn(id);
        return response;
    }
}