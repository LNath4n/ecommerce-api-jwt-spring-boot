package com.ecommerce.FerreViky.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.ecommerce.FerreViky.repository.ProductRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.List;
import java.util.function.Consumer;
import java.util.stream.IntStream;

@ExtendWith(MockitoExtension.class)
@DisplayName("ViewCounterService - Unit tests")
class ViewCounterServiceTest {

    @Mock
    private StringRedisTemplate redis;
    @Mock
    private ValueOperations<String, String> valueOps;
    @Mock
    private ProductRepository productRepository;
    @Mock
    private Cursor<String> cursor;
    @Mock
    private Cursor<String> emptyCursor;

    private ViewCounterService service;

    @BeforeEach
    void setUp() {
        // lenient: no todos los tests pasan por opsForValue
        lenient().when(redis.opsForValue()).thenReturn(valueOps);
        service = new ViewCounterService(redis, productRepository);
    }

    //  increment

    @Test
    @DisplayName("When Redis is available, a view increments the product counter in Redis and does not touch the database")
    void increment_redisUp_incrementsRedisCounter() {
        // Act
        service.increment(5L);

        // Assert
        verify(valueOps).increment("product:views:5");
        verifyNoInteractions(productRepository);
    }

    @Test
    @DisplayName("When Redis is down, the view does not throw and is buffered locally until the next flush")
    void increment_redisDown_buffersLocallyAndFlushPersistsIt() {
        // Arrange
        redisIsDown();
        stubScan();

        // Act
        assertDoesNotThrow(() -> service.increment(5L));
        verifyNoInteractions(productRepository);          // todavía no se escribe nada
        service.flush();

        // Assert
        verify(productRepository).addViews(5L, 1L);
    }

    @Test
    @DisplayName("When Redis is down, several views of the same product are accumulated")
    void increment_redisDown_accumulatesViews() {
        // Arrange
        redisIsDown();
        stubScan();

        // Act
        service.increment(5L);
        service.increment(5L);
        service.increment(5L);
        service.flush();

        // Assert
        verify(productRepository).addViews(5L, 3L);
    }

    @Test
    @DisplayName("When many threads add views while Redis is down, no view is lost")
    void increment_redisDown_concurrentViewsAreNotLost() {
        // Arrange
        redisIsDown();
        stubScan();

        // Act
        IntStream.range(0, 1000).parallel().forEach(i -> service.increment(5L));
        service.flush();

        // Assert
        verify(productRepository).addViews(5L, 1000L);
    }

    //  flush: lectura de Redis

    @Test
    @DisplayName("When flushing, it scans the product view counters in batches of 100 and closes the cursor")
    void flush_scansProductCountersAndClosesCursor() throws Exception {
        // Arrange
        stubScan();

        // Act
        service.flush();

        // Assert
        ArgumentCaptor<ScanOptions> options = ArgumentCaptor.forClass(ScanOptions.class);
        verify(redis).scan(options.capture());
        assertEquals("product:views:*", options.getValue().getPattern());
        assertEquals(100L, options.getValue().getCount());
        verify(cursor).close();
    }

    @Test
    @DisplayName("When Redis has counters, each one is persisted with a single update per product")
    void flush_persistsEachCounter() {
        // Arrange
        stubScan("product:views:5", "product:views:7");
        when(valueOps.getAndDelete("product:views:5")).thenReturn("3");
        when(valueOps.getAndDelete("product:views:7")).thenReturn("10");

        // Act
        service.flush();

        // Assert
        verify(productRepository).addViews(5L, 3L);
        verify(productRepository).addViews(7L, 10L);
        verifyNoMoreInteractions(productRepository);
    }

    @Test
    @DisplayName("When another instance already took the counter (GETDEL returns null), nothing is persisted")
    void flush_counterAlreadyProcessed_doesNothing() {
        // Arrange
        stubScan("product:views:5");
        when(valueOps.getAndDelete("product:views:5")).thenReturn(null);

        // Act
        service.flush();

        // Assert
        verifyNoInteractions(productRepository);
    }

    @ParameterizedTest
    @CsvSource({
            "product:views:abc, 5",     // id que no es número
            "product:views:5,   xyz",   // valor que no es número
            "product:views:5,   1.5"    // valor decimal
    })
    @DisplayName("When the counter key or value is invalid, it is ignored and nothing is persisted")
    void flush_invalidCounter_isIgnored(String key, String raw) {
        // Arrange
        stubScan(key);
        when(valueOps.getAndDelete(key)).thenReturn(raw);

        // Act
        assertDoesNotThrow(() -> service.flush());

        // Assert
        verifyNoInteractions(productRepository);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-4"})
    @DisplayName("When the counter is zero or negative, it is ignored and nothing is persisted")
    void flush_nonPositiveCounter_isIgnored(String raw) {
        // Arrange
        stubScan("product:views:5");
        when(valueOps.getAndDelete("product:views:5")).thenReturn(raw);

        // Act
        service.flush();

        // Assert
        verifyNoInteractions(productRepository);
    }

    //  flush: la base de datos falla

    @Test
    @DisplayName("When the database fails, the views are returned to the Redis counter")
    void flush_dbFails_returnsViewsToRedis() {
        // Arrange
        stubScan("product:views:5");
        when(valueOps.getAndDelete("product:views:5")).thenReturn("3");
        doThrow(new RuntimeException("db down")).when(productRepository).addViews(5L, 3L);

        // Act
        assertDoesNotThrow(() -> service.flush());

        // Assert
        verify(valueOps).increment("product:views:5", 3L);
    }

    @Test
    @DisplayName("When the database and Redis both fail, the views are buffered locally and persisted in the next flush")
    void flush_dbAndRedisFail_buffersLocallyAndRetriesNextFlush() {
        // Arrange
        when(redis.scan(any(ScanOptions.class))).thenReturn(cursor, emptyCursor);
        stubCursor(cursor, "product:views:5");
        when(valueOps.getAndDelete("product:views:5")).thenReturn("3");
        // 1a vez la base de datos falla, 2a vez funciona
        doThrow(new RuntimeException("db down")).doNothing().when(productRepository).addViews(5L, 3L);
        when(valueOps.increment("product:views:5", 3L)).thenThrow(new RuntimeException("redis down"));

        // Act
        service.flush();   // falla todo: las 3 vistas pasan al buffer local
        service.flush();   // el buffer local se vacía a la base de datos

        // Assert
        verify(productRepository, times(2)).addViews(5L, 3L);
    }

    //  flush: buffer local

    @Test
    @DisplayName("When flushing, the local buffer is persisted before scanning Redis")
    void flush_drainsLocalBufferBeforeScanningRedis() {
        // Arrange
        redisIsDown();
        stubScan();
        service.increment(5L);

        // Act
        service.flush();

        // Assert
        InOrder inOrder = inOrder(productRepository, redis);
        inOrder.verify(productRepository).addViews(5L, 1L);
        inOrder.verify(redis).scan(any(ScanOptions.class));
    }

    @Test
    @DisplayName("When the database fails with buffered views, they are kept and retried in the next flush")
    void flush_dbFailsWithBufferedViews_keepsThemForRetry() {
        // Arrange
        redisIsDown();
        stubScan();
        doThrow(new RuntimeException("db down")).doNothing().when(productRepository).addViews(5L, 1L);
        service.increment(5L);

        // Act
        service.flush();   // falla: las vistas se conservan
        service.flush();   // reintento exitoso

        // Assert
        verify(productRepository, times(2)).addViews(5L, 1L);
    }

    @Test
    @DisplayName("When the buffered views were already persisted, the next flush does not write them again")
    void flush_persistedBufferIsNotWrittenTwice() {
        // Arrange
        redisIsDown();
        stubScan();
        service.increment(5L);

        // Act
        service.flush();
        service.flush();

        // Assert
        verify(productRepository, times(1)).addViews(5L, 1L);
    }

    //  flush: Redis falla

    @Test
    @DisplayName("When the Redis scan fails, flush does not throw (the next cycle retries)")
    void flush_scanFails_doesNotThrow() {
        // Arrange
        when(redis.scan(any(ScanOptions.class))).thenThrow(new RuntimeException("redis down"));

        // Act + Assert
        assertDoesNotThrow(() -> service.flush());
        verifyNoInteractions(productRepository);
    }

    @Test
    @DisplayName("When reading a counter from Redis fails, flush does not throw")
    void flush_readingCounterFails_doesNotThrow() {
        // Arrange
        stubScan("product:views:5");
        when(valueOps.getAndDelete("product:views:5")).thenThrow(new RuntimeException("redis down"));

        // Act + Assert
        assertDoesNotThrow(() -> service.flush());
        verifyNoInteractions(productRepository);
    }

    //  onShutdown

    @Test
    @DisplayName("When the application shuts down, it persists the buffered views without touching Redis")
    void onShutdown_persistsBufferedViews() {
        // Arrange
        redisIsDown();
        service.increment(5L);
        service.increment(5L);

        // Act
        service.onShutdown();

        // Assert
        verify(productRepository).addViews(5L, 2L);
        verify(redis, never()).scan(any(ScanOptions.class));
    }

    //  helpers

    /** Simula que Redis no responde al sumar una vista. */
    private void redisIsDown() {
        when(valueOps.increment(anyString())).thenThrow(new RuntimeException("redis down"));
    }

    /** redis.scan(...) devuelve un cursor que entrega esas llaves (ninguna => cursor vacío). */
    private void stubScan(String... keys) {
        when(redis.scan(any(ScanOptions.class))).thenReturn(cursor);
        stubCursor(cursor, keys);
    }

    /**
     * forEachRemaining es un método default de Iterator: en un mock no hace nada,
     * así que se le enseña a entregar las llaves al consumidor.
     */
    @SuppressWarnings("unchecked")
    private void stubCursor(Cursor<String> target, String... keys) {
        doAnswer(inv -> {
            Consumer<String> consumer = inv.getArgument(0);
            List.of(keys).forEach(consumer);
            return null;
        }).when(target).forEachRemaining(any());
    }
}