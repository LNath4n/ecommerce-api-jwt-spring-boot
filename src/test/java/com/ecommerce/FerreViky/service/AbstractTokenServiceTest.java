package com.ecommerce.FerreViky.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.ecommerce.FerreViky.models.VerificationToken;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;

@ExtendWith(MockitoExtension.class)
abstract class AbstractTokenServiceTestBase {

    protected static final String TABLE_NAME = "tokens-table";
    protected static final long TTL_MINUTES = 15;

    @Mock
    protected DynamoDbEnhancedClient client;
    @Mock
    protected DynamoDbTable<VerificationToken> table;

    protected AbstractTokenService service;

    /** Construye el servicio concreto que se está probando. */
    protected abstract AbstractTokenService createService(
            DynamoDbEnhancedClient client, String tableName, long ttlMinutes);

    /** Excepción que ese servicio lanza cuando rechaza un token. */
    protected abstract Class<? extends RuntimeException> expectedException();

    @BeforeEach
    void setUp() {
        when(client.table(eq(TABLE_NAME), ArgumentMatchers.<TableSchema<VerificationToken>>any()))
                .thenReturn(table);
        service = createService(client, TABLE_NAME, TTL_MINUTES);
    }

    //  constructor

    @Test
    @DisplayName("When created, the service binds to the configured DynamoDB table")
    void constructor_bindsToConfiguredTable() {
        // Assert (el stub de setUp solo responde con ese nombre exacto de tabla)
        verify(client).table(eq(TABLE_NAME), ArgumentMatchers.<TableSchema<VerificationToken>>any());
    }

    //  create

    @Test
    @DisplayName("When creating a token, it returns a URL-safe Base64 string of 43 characters (32 bytes, no padding)")
    void create_returnsUrlSafeToken() {
        // Act
        String token = service.create(7L);

        // Assert
        assertTrue(token.matches("[A-Za-z0-9_-]{43}"), "token inesperado: " + token);
    }

    @Test
    @DisplayName("When creating a token, only its SHA-256 hash is stored, never the plain token")
    void create_storesHashNotRawToken() {
        // Act
        String token = service.create(7L);

        // Assert
        VerificationToken saved = savedItem();
        assertEquals(sha256(token), saved.getTokenHash());
        assertNotEquals(token, saved.getTokenHash());
    }

    @Test
    @DisplayName("When creating a token, it stores the customer id and an expiration of now plus the configured TTL")
    void create_storesCustomerIdAndExpiration() {
        // Arrange
        long before = Instant.now().getEpochSecond();

        // Act
        service.create(7L);

        // Assert
        long after = Instant.now().getEpochSecond();
        VerificationToken saved = savedItem();
        assertEquals(7L, saved.getCustomerId());
        assertTrue(saved.getExpiresAt() >= before + TTL_MINUTES * 60);
        assertTrue(saved.getExpiresAt() <= after + TTL_MINUTES * 60);
    }

    @Test
    @DisplayName("When creating two tokens, they are different")
    void create_generatesDifferentTokens() {
        // Act
        String first = service.create(7L);
        String second = service.create(7L);

        // Assert
        assertNotEquals(first, second);
    }

    //  consume

    @Test
    @DisplayName("When consuming a valid token, it returns the customer id and deletes the item using the token hash as key")
    void consume_valid_returnsCustomerIdAndDeletesByHash() {
        // Arrange
        VerificationToken stored = tokenItem(7L, Instant.now().plusSeconds(600).getEpochSecond());
        when(table.deleteItem(any(Key.class))).thenReturn(stored);

        // Act
        Long customerId = service.consume("RAW-TOKEN");

        // Assert
        assertEquals(7L, customerId);
        ArgumentCaptor<Key> key = ArgumentCaptor.forClass(Key.class);
        verify(table).deleteItem(key.capture());
        assertEquals(sha256("RAW-TOKEN"), key.getValue().partitionKeyValue().s());
    }

    @Test
    @DisplayName("When the token does not exist or was already used, it throws the service's invalid token exception")
    void consume_notFound_throwsInvalidToken() {
        // Arrange (DynamoDB devuelve null cuando no había nada que borrar)
        when(table.deleteItem(any(Key.class))).thenReturn(null);

        // Act + Assert
        assertThrows(expectedException(), () -> service.consume("RAW-TOKEN"));
    }

    @Test
    @DisplayName("When the token has expired, it throws the invalid token exception (and the item is still deleted)")
    void consume_expired_throwsInvalidTokenButStillDeletes() {
        // Arrange
        VerificationToken expired = tokenItem(7L, Instant.now().minusSeconds(60).getEpochSecond());
        when(table.deleteItem(any(Key.class))).thenReturn(expired);

        // Act + Assert
        assertThrows(expectedException(), () -> service.consume("RAW-TOKEN"));
        verify(table).deleteItem(any(Key.class));   // se borra aunque esté vencido: limpieza
    }

    //  create + consume

    @Test
    @DisplayName("When a token created by the service is consumed, it is recognized and returns the same customer id")
    void createThenConsume_roundTrip() {
        // Arrange
        String token = service.create(7L);
        VerificationToken saved = savedItem();
        // simula DynamoDB: solo "encuentra" el item si la llave es el hash guardado
        when(table.deleteItem(any(Key.class))).thenAnswer(inv -> {
            Key key = inv.getArgument(0);
            return saved.getTokenHash().equals(key.partitionKeyValue().s()) ? saved : null;
        });

        // Act
        Long customerId = service.consume(token);

        // Assert
        assertEquals(7L, customerId);
    }

    //  helpers

    private VerificationToken savedItem() {
        ArgumentCaptor<VerificationToken> captor = ArgumentCaptor.forClass(VerificationToken.class);
        verify(table, atLeastOnce()).putItem(captor.capture());
        return captor.getValue();
    }

    private VerificationToken tokenItem(Long customerId, long expiresAt) {
        VerificationToken item = new VerificationToken();
        item.setCustomerId(customerId);
        item.setExpiresAt(expiresAt);
        return item;
    }

    private static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}