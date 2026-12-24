package com.ecommerce.FerreViky.service;

import static com.ecommerce.FerreViky.utils.CustomerFakes.*;
import static com.ecommerce.FerreViky.utils.ProductFakes.*;

import com.ecommerce.FerreViky.dto.dtos.favorite.FavoriteDTO.FavoriteResponse;
import com.ecommerce.FerreViky.exceptions.product.ProductExceptions.ProductNotFoundException;
import com.ecommerce.FerreViky.models.*;
import com.ecommerce.FerreViky.repository.FavoriteRepository;
import com.ecommerce.FerreViky.repository.ProductRepository;
import com.ecommerce.FerreViky.service.storageService.contract.StorageService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("FavoriteService - Unit tests")
class FavoriteServiceTest {
    @Mock private FavoriteRepository favoriteRepository;
    @Mock private ProductRepository productRepository;
    @Mock private StorageService storageService;

    @Captor private ArgumentCaptor<List<Favorite>> favoritesCaptor;

    @InjectMocks private FavoriteService favoriteService;

    //  addFavorite
    @Test
    @DisplayName("When adding a product that does not exist, it throws ProductNotFoundException")
    void addFavorite_productNotFound_throwsProductNotFound() {
        // Arrange
        Customer c = fakeCustomer();
        when(productRepository.findById(9L)).thenReturn(Optional.empty());

        // Act + Assert
        assertThrows(ProductNotFoundException.class, () -> favoriteService.addFavorite(9L, c));
        verifyNoInteractions(favoriteRepository);
    }

    @Test
    @DisplayName("When adding an inactive product, it throws ProductNotFoundException")
    void addFavorite_inactiveProduct_throwsProductNotFound() {
        // Arrange
        Customer c = fakeCustomer();
        Product p = fakeProduct(prod -> prod.setActive(false));
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));

        // Act + Assert
        assertThrows(ProductNotFoundException.class, () -> favoriteService.addFavorite(p.getId(), c));
        verifyNoInteractions(favoriteRepository);
    }

    @Test
    @DisplayName("When adding a new favorite, it is saved with customer, product and date")
    void addFavorite_newProduct_saves() {
        // Arrange
        Customer c = fakeCustomer();
        Product p = fakeProduct();
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(favoriteRepository.existsByCustomerIdAndProductId(c.getId(), p.getId())).thenReturn(false);

        // Act
        favoriteService.addFavorite(p.getId(), c);

        // Assert
        ArgumentCaptor<Favorite> captor = ArgumentCaptor.forClass(Favorite.class);
        verify(favoriteRepository).save(captor.capture());

        Favorite saved = captor.getValue();
        assertEquals(c, saved.getCustomer());
        assertEquals(p, saved.getProduct());
        assertNotNull(saved.getCreatedAt());
    }

    @Test
    @DisplayName("When the product is already a favorite, nothing is saved")
    void addFavorite_alreadyFavorite_doesNothing() {
        // Arrange
        Customer c = fakeCustomer();
        Product p = fakeProduct();
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(favoriteRepository.existsByCustomerIdAndProductId(c.getId(), p.getId())).thenReturn(true);

        // Act
        favoriteService.addFavorite(p.getId(), c);

        // Assert
        verify(favoriteRepository, never()).save(any());
    }

    @Test
    @DisplayName("When another request saves the same favorite first, the error is ignored")
    void addFavorite_concurrentInsert_isIgnored() {
        // Arrange
        Customer c = fakeCustomer();
        Product p = fakeProduct();
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(favoriteRepository.existsByCustomerIdAndProductId(c.getId(), p.getId()))
                .thenReturn(false, true);   // not there at first, there after the failed save
        when(favoriteRepository.save(any(Favorite.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate"));

        // Act + Assert
        assertDoesNotThrow(() -> favoriteService.addFavorite(p.getId(), c));
    }

    @Test
    @DisplayName("When saving fails for a reason other than a duplicate, the exception is rethrown")
    void addFavorite_otherIntegrityError_rethrows() {
        // Arrange
        Customer c = fakeCustomer();
        Product p = fakeProduct();
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(favoriteRepository.existsByCustomerIdAndProductId(c.getId(), p.getId()))
                .thenReturn(false, false);
        when(favoriteRepository.save(any(Favorite.class)))
                .thenThrow(new DataIntegrityViolationException("foreign key"));

        // Act + Assert
        assertThrows(DataIntegrityViolationException.class,
                () -> favoriteService.addFavorite(p.getId(), c));
    }

    //  addFavorites
    @Test
    @DisplayName("When adding a batch, it saves only the active products that are not favorites yet")
    void addFavorites_mixedIds_savesOnlyNewActiveOnes() {
        // Arrange
        Customer c = fakeCustomer();
        Product nuevo = fakeProduct(prod -> prod.setId(1L));
        Product yaFavorito = fakeProduct(prod -> prod.setId(2L));
        Product inactivo = fakeProduct(prod -> {prod.setId(3L); prod.setActive(false);});

        when(favoriteRepository.findFavoriteProductIds(eq(c.getId()), any())).thenReturn(Set.of(2L));
        when(productRepository.findAllById(any())).thenReturn(List.of(nuevo, yaFavorito, inactivo));

        // Act
        favoriteService.addFavorites(List.of(1L, 1L, 2L, 3L, 99L), c);   // 1 repeated, 99 does not exist

        // Assert
        verify(favoriteRepository).saveAll(favoritesCaptor.capture());
        assertEquals(1, favoritesCaptor.getValue().size());
        assertEquals(nuevo, favoritesCaptor.getValue().get(0).getProduct());
    }

    @Test
    @DisplayName("When the batch collides with another request, it is retried once")
    void addFavorites_concurrentInsert_retries() {
        // Arrange
        Customer c = fakeCustomer();
        Product p = fakeProduct(prod -> prod.setId(1L));

        when(favoriteRepository.findFavoriteProductIds(eq(c.getId()), any()))
                .thenReturn(Set.of(), Set.of(1L));
        when(productRepository.findAllById(any())).thenReturn(List.of(p));
        when(favoriteRepository.saveAll(any()))
                .thenThrow(new DataIntegrityViolationException("duplicate"))
                .thenReturn(List.of());

        // Act + Assert
        assertDoesNotThrow(() -> favoriteService.addFavorites(List.of(1L), c));
        verify(favoriteRepository, times(2)).saveAll(any());
    }

    //  removeFavorite
    @Test
    @DisplayName("When removing a favorite, it deletes it for that customer and product")
    void removeFavorite_exists_deletes() {
        // Arrange
        Customer c = fakeCustomer();
        when(favoriteRepository.deleteByCustomerAndProduct(c.getId(), 1L)).thenReturn(1);

        // Act
        favoriteService.removeFavorite(1L, c);

        // Assert
        verify(favoriteRepository).deleteByCustomerAndProduct(c.getId(), 1L);
    }

    @Test
    @DisplayName("When removing a product that is not a favorite, it does not fail")
    void removeFavorite_notFavorite_doesNotThrow() {
        // Arrange
        Customer c = fakeCustomer();
        when(favoriteRepository.deleteByCustomerAndProduct(c.getId(), 99L)).thenReturn(0);

        // Act + Assert
        assertDoesNotThrow(() -> favoriteService.removeFavorite(99L, c));
    }

    //  getFavorites
    @Test
    @DisplayName("When getting favorites, it maps each product and resolves its image URL")
    void getFavorites_exists_returnsMappedPage() {
        // Arrange
        Customer c = fakeCustomer();
        Product p = fakeProduct(prod -> prod.setImageKey("products/steam.png"));
        LocalDateTime addedAt = LocalDateTime.of(2026, 12, 23, 22, 0);

        Favorite favorite = new Favorite();
        favorite.setCustomer(c);
        favorite.setProduct(p);
        favorite.setCreatedAt(addedAt);

        when(favoriteRepository.findByCustomerIdAndProductActiveTrue(eq(c.getId()), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(favorite)));
        when(storageService.getPublicUrl("products/steam.png")).thenReturn("https://cdn/steam.png");

        // Act
        Page<FavoriteResponse> result = favoriteService.getFavorites(c, 0, 20);

        // Assert
        assertEquals(1, result.getContent().size());
        FavoriteResponse response = result.getContent().get(0);
        assertEquals(p.getId(), response.productId());
        assertEquals(p.getName(), response.name());
        assertEquals("https://cdn/steam.png", response.imageUrl());
        assertEquals(addedAt, response.addedAt());
    }

    @Test
    @DisplayName("When page and size are out of range, they are adjusted and sorted by newest")
    void getFavorites_outOfRange_clampsPageAndSize() {
        // Arrange
        Customer c = fakeCustomer();
        when(favoriteRepository.findByCustomerIdAndProductActiveTrue(eq(c.getId()), any(Pageable.class)))
                .thenReturn(Page.empty());

        // Act
        favoriteService.getFavorites(c, -1, 500);
        favoriteService.getFavorites(c, 2, 0);

        // Assert
        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(favoriteRepository, times(2))
                .findByCustomerIdAndProductActiveTrue(eq(c.getId()), captor.capture());

        Pageable tooBig = captor.getAllValues().get(0);
        assertEquals(0, tooBig.getPageNumber());
        assertEquals(50, tooBig.getPageSize());
        assertEquals(Sort.Order.desc("createdAt"), tooBig.getSort().getOrderFor("createdAt"));

        Pageable tooSmall = captor.getAllValues().get(1);
        assertEquals(2, tooSmall.getPageNumber());
        assertEquals(1, tooSmall.getPageSize());
    }

    //  getFavoriteIds
    @Test
    @DisplayName("When getting favorite IDs, it returns the customer's product IDs")
    void getFavoriteIds_exists_returnsIds() {
        // Arrange
        Customer c = fakeCustomer();
        when(favoriteRepository.findAllProductIds(c.getId())).thenReturn(List.of(1L, 2L));

        // Act
        List<Long> result = favoriteService.getFavoriteIds(c);

        // Assert
        assertEquals(List.of(1L, 2L), result);
    }

    @Test
    @DisplayName("When the customer has no favorites, it returns an empty list")
    void getFavoriteIds_noFavorites_returnsEmptyList() {
        // Arrange
        Customer c = fakeCustomer();
        when(favoriteRepository.findAllProductIds(c.getId())).thenReturn(List.of());

        // Act + Assert
        assertTrue(favoriteService.getFavoriteIds(c).isEmpty());
    }
}