package com.ecommerce.FerreViky.service;

import static com.ecommerce.FerreViky.models.VirtualCode.CodeStatus.AVAILABLE;
import static com.ecommerce.FerreViky.utils.CartFakes.*;
import static com.ecommerce.FerreViky.utils.CustomerFakes.*;
import static com.ecommerce.FerreViky.utils.ProductFakes.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.ecommerce.FerreViky.dto.dtos.cart.CartDTO.UpdateCartItemQuantityRequest;
import com.ecommerce.FerreViky.dto.dtos.cart.CartDTO.AddCartItemRequest;
import com.ecommerce.FerreViky.dto.dtos.cart.CartDTO.CartResponse;
import com.ecommerce.FerreViky.exceptions.cart.CartExceptions.*;
import com.ecommerce.FerreViky.exceptions.product.ProductExceptions.*;
import com.ecommerce.FerreViky.models.*;
import com.ecommerce.FerreViky.repository.CartRepository;
import com.ecommerce.FerreViky.repository.VirtualCodeRepository;
import com.ecommerce.FerreViky.repository.VirtualCodeRepository.ProductStock;
import com.ecommerce.FerreViky.repository.ProductRepository;
import com.ecommerce.FerreViky.service.storageService.contract.StorageService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.List;
import java.util.Optional;

@ExtendWith(MockitoExtension.class)
@DisplayName("CartService - Unit tests")
class CartServiceTest {
    @Mock private ProductRepository productRepository;
    @Mock private CartRepository cartRepository;
    @Mock private VirtualCodeRepository virtualCodeRepository;
    @Mock private StorageService storageService;

    @InjectMocks private CartService cartService;

    //  addOrUpdateCartItem
    @Test
    @DisplayName("When adding a product that does not exist, it throws ProductNotFoundException")
    void addOrUpdateCartItem_productNotFound_throwsProductNotFound() {
        // Arrange
        Customer c = fakeCustomer();
        AddCartItemRequest dto = new AddCartItemRequest(9L,9);

        // Act
        when(productRepository.findById(9L)).thenReturn(Optional.empty());

        // Assert
        assertThrows(ProductNotFoundException.class,()-> cartService.addOrUpdateCartItem(dto,c));
    }

    @Test
    @DisplayName("When adding an inactive product, it throws ProductNotFoundException")
    void addOrUpdateCartItem_inactiveProduct_throwsProductNotFound() {
        // Arrange
        Customer c = fakeCustomer();
        Product p = fakeProduct(producto -> {producto.setActive(false);});
        AddCartItemRequest dto = new AddCartItemRequest(p.getId(),9);

        // Act
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));

        // Assert
        assertThrows(ProductNotFoundException.class,()-> cartService.addOrUpdateCartItem(dto,c));
    }

    @Test
    @DisplayName("When adding a product with a zero or negative quantity, it throws InvalidQuantityException")
    void addOrUpdateCartItem_invalidQuantity_throwsInvalidQuantity() {
        // Arrange
        Customer c = fakeCustomer();
        Product p = fakeProduct();
        AddCartItemRequest dtoCero = newAddCartItemRequest(p.getId(), 0);
        AddCartItemRequest dtoNegativo = newAddCartItemRequest(p.getId(), -7);

        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));

        // Act + Assert
        assertThrows(InvalidQuantityException.class, () -> cartService.addOrUpdateCartItem(dtoCero, c));
        assertThrows(InvalidQuantityException.class, () -> cartService.addOrUpdateCartItem(dtoNegativo, c));
        verifyNoInteractions(cartRepository);
    }
    @Test
    @DisplayName("When adding a product for a customer without a cart, the cart is created and saved")
    void addOrUpdateCartItem_customerWithoutCart_createsNewCart() {
        // Arrange
        Customer c = fakeCustomer();
        Product p = fakeProduct();
        AddCartItemRequest dto = newAddCartItemRequest(p.getId(), 2);

        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(cartRepository.findByCustomerForUpdate(c)).thenReturn(Optional.empty());
        when(cartRepository.saveAndFlush(any(Cart.class))).thenAnswer(inv -> inv.getArgument(0));
        when(virtualCodeRepository.countByProductIdAndStatus(p.getId(), AVAILABLE))
                .thenReturn(5L);

        // Act
        cartService.addOrUpdateCartItem(dto, c);

        // Assert
        ArgumentCaptor<Cart> captor = ArgumentCaptor.forClass(Cart.class);
        verify(cartRepository, times(2)).saveAndFlush(captor.capture());

        Cart guardado = captor.getValue();
        assertEquals(c, guardado.getCustomer());
        assertNotNull(guardado.getCreatedAt());
        assertEquals(1, guardado.getItems().size());
        assertEquals(p, guardado.getItems().get(0).getProduct());
        assertEquals(2, guardado.getItems().get(0).getQuantity());
    }
    @Test
    @DisplayName("When adding a new product to the cart, it is added as a line with the requested quantity")
    void addOrUpdateCartItem_newProduct_addsNewLine() {
        // Arrange
        Customer c = fakeCustomer();
        Product existente = fakeProduct(p -> p.setId(1L));
        Product nuevo = fakeProduct(p -> p.setId(2L));
        Cart cart = fakeCart(car -> car.setCustomer(c));
        addCartItem(cart, existente, 1);            // the cart already has ANOTHER product
        AddCartItemRequest dto = newAddCartItemRequest(2L, 3);

        when(productRepository.findById(2L)).thenReturn(Optional.of(nuevo));
        when(cartRepository.findByCustomerForUpdate(c)).thenReturn(Optional.of(cart));
        when(virtualCodeRepository.countByProductIdAndStatus(2L, AVAILABLE))
                .thenReturn(10L);

        // Act
        cartService.addOrUpdateCartItem(dto, c);

        // Assert
        assertEquals(2, cart.getItems().size());
        ItemInCart lineaNueva = cart.getItems().get(1);
        assertEquals(nuevo, lineaNueva.getProduct());
        assertEquals(3, lineaNueva.getQuantity());
        assertEquals(cart, lineaNueva.getCart());
        verify(cartRepository).saveAndFlush(cart);
    }

    @Test
    @DisplayName("When adding a product that is already in the cart, the quantity is added to the existing line")
    void addOrUpdateCartItem_existingProduct_addsQuantity() {
        // Arrange
        Customer c = fakeCustomer();
        Product existente = fakeProduct(p -> p.setId(1L));
        Cart cart = fakeCart(car -> car.setCustomer(c));
        int cantidadExistente = 1;
        ItemInCart linea = addCartItem(cart, existente, cantidadExistente);            // the cart already has the product
        int cantidadDeseadaParaAgregar = 3;
        AddCartItemRequest dto = newAddCartItemRequest(existente.getId(), cantidadDeseadaParaAgregar);
        int cantidadDeseadaFinal = cantidadExistente + cantidadDeseadaParaAgregar;

        when(productRepository.findById(existente.getId())).thenReturn(Optional.of(existente));
        when(cartRepository.findByCustomerForUpdate(c)).thenReturn(Optional.of(cart));
        when(virtualCodeRepository.countByProductIdAndStatus(existente.getId(), AVAILABLE))
                .thenReturn(10L);

        // Act
        cartService.addOrUpdateCartItem(dto, c);

        // Assert
        assertEquals(1, cart.getItems().size());
        assertEquals(cantidadDeseadaFinal, linea.getQuantity());   // the SAME line was the one that changed
        verify(cartRepository).saveAndFlush(cart);
    }

    @Test
    @DisplayName("When requesting exactly the available stock, adding is allowed")
    void addOrUpdateCartItem_quantityEqualToStock_adds() {
        // Arrange
        Customer c = fakeCustomer();
        Product existente = fakeProduct(p -> p.setId(1L));
        Cart cart = fakeCart(car -> car.setCustomer(c));
        int cantidadExistente = 1;
        addCartItem(cart, existente, cantidadExistente);            // the cart already has the product
        int cantidadDeseadaParaAgregar = 3;
        AddCartItemRequest dto = newAddCartItemRequest(existente.getId(), cantidadDeseadaParaAgregar);
        int cantidadDeseadaFinal = cantidadExistente + cantidadDeseadaParaAgregar;

        when(productRepository.findById(existente.getId())).thenReturn(Optional.of(existente));
        when(cartRepository.findByCustomerForUpdate(c)).thenReturn(Optional.of(cart));
        when(virtualCodeRepository.countByProductIdAndStatus(existente.getId(), AVAILABLE))
                .thenReturn((long) cantidadDeseadaFinal);

        // Act
        cartService.addOrUpdateCartItem(dto, c);

        // Assert
        assertEquals(1, cart.getItems().size());
        assertEquals(cantidadDeseadaFinal, cart.getItems().get(0).getQuantity());
        verify(cartRepository).saveAndFlush(cart);
    }

    @Test
    @DisplayName("When adding more than the available stock, it throws QuantityExceededException")
    void addOrUpdateCartItem_exceedsStock_throwsQuantityExceeded() {
        // Arrange
        Customer c = fakeCustomer();
        Product existente = fakeProduct(p -> p.setId(1L));
        Cart cart = fakeCart(car -> car.setCustomer(c));   // empty cart: it only fails because of the requested amount
        int cantidadDeseada = 3;
        AddCartItemRequest dto = newAddCartItemRequest(existente.getId(), cantidadDeseada);

        when(productRepository.findById(existente.getId())).thenReturn(Optional.of(existente));
        when(cartRepository.findByCustomerForUpdate(c)).thenReturn(Optional.of(cart));
        when(virtualCodeRepository.countByProductIdAndStatus(existente.getId(), AVAILABLE))
                .thenReturn(2L);

        // Act + Assert
        assertThrows(QuantityExceededException.class, () -> cartService.addOrUpdateCartItem(dto, c));
        verify(cartRepository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("When adding to an existing line, stock is validated against the total quantity and not the requested one")
    void addOrUpdateCartItem_sumExceedsStock_throwsQuantityExceeded() {
        // Arrange
        Customer c = fakeCustomer();
        Product p = fakeProduct();
        Cart cart = fakeCart(car -> car.setCustomer(c));
        addCartItem(cart, p, 3);                       // already has 3 in the cart
        AddCartItemRequest dto = newAddCartItemRequest(p.getId(), 3);    // requests 3 more, so the total is 6

        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(cartRepository.findByCustomerForUpdate(c)).thenReturn(Optional.of(cart));
        when(virtualCodeRepository.countByProductIdAndStatus(p.getId(), AVAILABLE))
                .thenReturn(5L);                          // stock is 5

        // Act + Assert
        assertThrows(QuantityExceededException.class,
                () -> cartService.addOrUpdateCartItem(dto, c));
        verify(cartRepository, never()).saveAndFlush(any());
    }

    //  updateCartItemQuantity
    @Test
    @DisplayName("When updating the quantity for a customer without a cart, it throws CustomerCartNotFoundException")
    void updateCartItemQuantity_noCart_throwsCustomerCartNotFound() {
        // Arrange
        Customer c = fakeCustomer();
        UpdateCartItemQuantityRequest dto = newUpdateCartItemQuantityRequest(1L, 2);
        when(cartRepository.findByCustomerForUpdate(c)).thenReturn(Optional.empty());

        // Act + Assert
        assertThrows(CustomerCartNotFoundException.class,
                () -> cartService.updateCartItemQuantity(dto, c));
        verify(cartRepository, never()).save(any());
    }

    @Test
    @DisplayName("When updating the quantity of a product that is not in the cart, it throws ProductNotInCartException")
    void updateCartItemQuantity_productNotInCart_throwsProductNotInCart() {
        // Arrange
        Customer c = fakeCustomer();
        Product enCarrito = fakeProduct(p -> p.setId(1L));
        Cart cart = fakeCart(car -> car.setCustomer(c));
        addCartItem(cart, enCarrito, 2);
        UpdateCartItemQuantityRequest dto = newUpdateCartItemQuantityRequest(99L, 3);   // product 99 is not in the cart

        when(cartRepository.findByCustomerForUpdate(c)).thenReturn(Optional.of(cart));

        // Act + Assert
        assertThrows(ProductNotInCartException.class,
                () -> cartService.updateCartItemQuantity(dto, c));
        verify(cartRepository, never()).save(any());
    }

    @Test
    @DisplayName("When updating the quantity, it replaces the previous one instead of adding to it")
    void updateCartItemQuantity_validQuantity_replacesQuantity() {
        // Arrange
        Customer c = fakeCustomer();
        Product p = fakeProduct(prod -> prod.setId(1L));
        Cart cart = fakeCart(car -> car.setCustomer(c));
        ItemInCart linea = addCartItem(cart, p, 2);   // has 2
        UpdateCartItemQuantityRequest dto = newUpdateCartItemQuantityRequest(1L, 5);          // now wants 5 (adding would give 7)

        when(cartRepository.findByCustomerForUpdate(c)).thenReturn(Optional.of(cart));
        when(virtualCodeRepository.countByProductIdAndStatus(1L, AVAILABLE))
                .thenReturn(10L);

        // Act
        cartService.updateCartItemQuantity(dto, c);

        // Assert
        assertEquals(5, linea.getQuantity());
        assertEquals(1, cart.getItems().size());
        verify(cartRepository).save(cart);
    }

    @Test
    @DisplayName("When updating the quantity to zero, the line is removed from the cart")
    void updateCartItemQuantity_zeroQuantity_removesLine() {
        // Arrange
        Customer c = fakeCustomer();
        Product aBorrar = fakeProduct(p -> p.setId(1L));
        Product otro = fakeProduct(p -> p.setId(2L));
        Cart cart = fakeCart(car -> car.setCustomer(c));
        ItemInCart lineaBorrada = addCartItem(cart, aBorrar, 2);
        ItemInCart lineaOtra = addCartItem(cart, otro, 1);
        UpdateCartItemQuantityRequest dto = newUpdateCartItemQuantityRequest(1L, 0);

        when(cartRepository.findByCustomerForUpdate(c)).thenReturn(Optional.of(cart));

        // Act
        cartService.updateCartItemQuantity(dto, c);

        // Assert
        assertEquals(1, cart.getItems().size());
        assertFalse(cart.getItems().contains(lineaBorrada));
        assertTrue(cart.getItems().contains(lineaOtra));
        verifyNoInteractions(virtualCodeRepository);   // with quantity 0 it does not even check stock
        verify(cartRepository).save(cart);
    }

    @Test
    @DisplayName("When updating the quantity above the stock, it throws QuantityExceededException and keeps the previous quantity")
    void updateCartItemQuantity_exceedsStock_throwsQuantityExceeded() {
        // Arrange
        Customer c = fakeCustomer();
        Product p = fakeProduct(prod -> prod.setId(1L));
        Cart cart = fakeCart(car -> car.setCustomer(c));
        ItemInCart linea = addCartItem(cart, p, 2);
        UpdateCartItemQuantityRequest dto = newUpdateCartItemQuantityRequest(1L, 8);

        when(cartRepository.findByCustomerForUpdate(c)).thenReturn(Optional.of(cart));
        when(virtualCodeRepository.countByProductIdAndStatus(1L, AVAILABLE))
                .thenReturn(5L);

        // Act + Assert
        assertThrows(QuantityExceededException.class,
                () -> cartService.updateCartItemQuantity(dto, c));
        assertEquals(2, linea.getQuantity());   // still has the previous quantity
        verify(cartRepository, never()).save(any());
    }

    @Test
    @DisplayName("When updating the quantity to exactly the available stock, it is allowed")
    void updateCartItemQuantity_quantityEqualToStock_allows() {
        // Arrange
        Customer c = fakeCustomer();
        Product p = fakeProduct(prod -> prod.setId(1L));
        Cart cart = fakeCart(car -> car.setCustomer(c));
        ItemInCart linea = addCartItem(cart, p, 1);
        UpdateCartItemQuantityRequest dto = newUpdateCartItemQuantityRequest(1L, 10);

        when(cartRepository.findByCustomerForUpdate(c)).thenReturn(Optional.of(cart));
        when(virtualCodeRepository.countByProductIdAndStatus(1L, AVAILABLE))
                .thenReturn(10L);

        // Act
        cartService.updateCartItemQuantity(dto, c);

        // Assert
        assertEquals(10, linea.getQuantity());
        verify(cartRepository).save(cart);
    }

    //  removeProductFromCart
    @Test
    @DisplayName("When removing a product for a customer without a cart, it throws CustomerCartNotFoundException")
    void removeProductFromCart_noCart_throwsCustomerCartNotFound() {
        // Arrange
        Customer c = fakeCustomer();
        when(cartRepository.findByCustomerForUpdate(c)).thenReturn(Optional.empty());

        // Act + Assert
        assertThrows(CustomerCartNotFoundException.class,
                () -> cartService.removeProductFromCart(1L, c));
    }

    @Test
    @DisplayName("When removing a product that is not in the cart, it throws ProductNotInCartException")
    void removeProductFromCart_productNotInCart_throwsProductNotInCart() {
        // Arrange
        Customer c = fakeCustomer();
        Product enCarrito = fakeProduct(p -> p.setId(1L));
        Cart cart = fakeCart(car -> car.setCustomer(c));
        addCartItem(cart, enCarrito, 2);

        when(cartRepository.findByCustomerForUpdate(c)).thenReturn(Optional.of(cart));

        // Act + Assert
        assertThrows(ProductNotInCartException.class,
                () -> cartService.removeProductFromCart(99L, c));
        assertEquals(1, cart.getItems().size());   // nothing was touched
    }

    @Test
    @DisplayName("When removing a product, it disappears from the cart and the other lines are kept")
    void removeProductFromCart_exists_removesOnlyThatLine() {
        // Arrange
        Customer c = fakeCustomer();
        Product aBorrar = fakeProduct(p -> p.setId(1L));
        Product otro = fakeProduct(p -> p.setId(2L));
        Cart cart = fakeCart(car -> car.setCustomer(c));
        ItemInCart lineaBorrada = addCartItem(cart, aBorrar, 2);
        ItemInCart lineaOtra = addCartItem(cart, otro, 1);

        when(cartRepository.findByCustomerForUpdate(c)).thenReturn(Optional.of(cart));

        // Act
        cartService.removeProductFromCart(1L, c);

        // Assert
        assertEquals(1, cart.getItems().size());
        assertFalse(cart.getItems().contains(lineaBorrada));
        assertTrue(cart.getItems().contains(lineaOtra));
        verify(cartRepository, never()).save(any());   // relies on orphanRemoval
    }

    //  getCartByCustomer
    @Test
    @DisplayName("When getting the cart of a customer without a cart, it throws CartNotFoundException")
    void getCartByCustomer_notFound_throwsCartNotFound() {
        // Arrange
        Customer c = fakeCustomer();
        when(cartRepository.findByCustomerWithItems(c)).thenReturn(Optional.empty());

        // Act + Assert
        assertThrows(CartNotFoundException.class,
                () -> cartService.getCartByCustomer(c));
    }


    //  getCartByCustomerId
    @Test
    @DisplayName("When getting the cart by the id of a customer without a cart, it throws CartNotFoundException")
    void getCartByCustomerId_notFound_throwsCartNotFound() {
        // Arrange
        when(cartRepository.findByCustomerId(5L)).thenReturn(Optional.empty());

        // Act + Assert
        assertThrows(CartNotFoundException.class,
                () -> cartService.getCartByCustomerId(5L));
    }


    //  NEW TESTS

    //  addOrUpdateCartItem (new)
    @Test
    @DisplayName("When creating the cart and the database rejects it for integrity, it throws ConcurrentCartUpdateException")
    void addOrUpdateCartItem_dataIntegrityWhenCreatingCart_throwsConcurrentConflict() {
        // Arrange
        Customer c = fakeCustomer();
        Product p = fakeProduct();
        AddCartItemRequest dto = newAddCartItemRequest(p.getId(), 2);

        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(cartRepository.findByCustomerForUpdate(c)).thenReturn(Optional.empty());
        when(cartRepository.saveAndFlush(any(Cart.class)))
                .thenThrow(new DataIntegrityViolationException("unique cart per customer"));

        // Act + Assert
        assertThrows(ConcurrentCartUpdateException.class,
                () -> cartService.addOrUpdateCartItem(dto, c));
    }

    @Test
    @DisplayName("When saving the cart and the database rejects it for integrity, it throws ConcurrentCartUpdateException")
    void addOrUpdateCartItem_dataIntegrityWhenSaving_throwsConcurrentConflict() {
        // Arrange
        Customer c = fakeCustomer();
        Product p = fakeProduct();
        Cart cart = fakeCart(car -> car.setCustomer(c));
        AddCartItemRequest dto = newAddCartItemRequest(p.getId(), 1);

        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(cartRepository.findByCustomerForUpdate(c)).thenReturn(Optional.of(cart));
        when(virtualCodeRepository.countByProductIdAndStatus(p.getId(), AVAILABLE))
                .thenReturn(10L);
        when(cartRepository.saveAndFlush(cart))
                .thenThrow(new DataIntegrityViolationException("conflict"));

        // Act + Assert
        assertThrows(ConcurrentCartUpdateException.class,
                () -> cartService.addOrUpdateCartItem(dto, c));
    }

    @Test
    @DisplayName("When the resulting quantity overflows an int, it throws ArithmeticException before validating stock")
    void addOrUpdateCartItem_quantityOverflow_throwsArithmeticException() {
        // Arrange
        Customer c = fakeCustomer();
        Product p = fakeProduct();
        Cart cart = fakeCart(car -> car.setCustomer(c));
        addCartItem(cart, p, Integer.MAX_VALUE);
        AddCartItemRequest dto = newAddCartItemRequest(p.getId(), 1);

        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(cartRepository.findByCustomerForUpdate(c)).thenReturn(Optional.of(cart));

        // Act + Assert
        assertThrows(ArithmeticException.class,
                () -> cartService.addOrUpdateCartItem(dto, c));
        verify(cartRepository, never()).saveAndFlush(any());
    }

    //  clearCart
    @Test
    @DisplayName("When clearing the cart, all lines are removed but the cart is kept")
    void clearCart_exists_removesAllLines() {
        // Arrange
        Customer c = fakeCustomer();
        Cart cart = fakeCart(car -> car.setCustomer(c));
        addCartItem(cart, fakeProduct(p -> p.setId(1L)), 2);
        addCartItem(cart, fakeProduct(p -> p.setId(2L)), 1);

        when(cartRepository.findByCustomerForUpdate(c)).thenReturn(Optional.of(cart));

        // Act
        cartService.clearCart(c);

        // Assert
        assertTrue(cart.getItems().isEmpty());
        verify(cartRepository, never()).delete(any());
    }

    @Test
    @DisplayName("When clearing the cart of a customer without a cart, it throws CustomerCartNotFoundException")
    void clearCart_noCart_throwsCustomerCartNotFound() {
        // Arrange
        Customer c = fakeCustomer();
        when(cartRepository.findByCustomerForUpdate(c)).thenReturn(Optional.empty());

        // Act + Assert
        assertThrows(CustomerCartNotFoundException.class,
                () -> cartService.clearCart(c));
    }

    //  getCartByCustomer / getCartByCustomerId (success)
    @Test
    @DisplayName("When getting an existing cart, it returns the DTO and resolves each product's image URL")
    void getCartByCustomer_exists_returnsDtoAndResolvesImageUrls() {
        // Arrange
        Customer c = fakeCustomer();
        Product p = fakeProduct(prod -> prod.setId(1L));
        Cart cart = fakeCart(car -> car.setCustomer(c));
        addCartItem(cart, p, 2);

        when(cartRepository.findByCustomerWithItems(c)).thenReturn(Optional.of(cart));

        // Act
        CartResponse resultado = cartService.getCartByCustomer(c);

        // Assert
        assertNotNull(resultado);
        verify(storageService).getPublicUrl(p.getImageKey());
    }

    @Test
    @DisplayName("When getting a cart by customer id, it returns the DTO and resolves each product's image URL")
    void getCartByCustomerId_exists_returnsDtoAndResolvesImageUrls() {
        // Arrange
        Customer c = fakeCustomer();
        Product p = fakeProduct(prod -> prod.setId(1L));
        Cart cart = fakeCart(car -> car.setCustomer(c));
        addCartItem(cart, p, 2);

        when(cartRepository.findByCustomerId(c.getId())).thenReturn(Optional.of(cart));

        // Act
        CartResponse resultado = cartService.getCartByCustomerId(c.getId());

        // Assert
        assertNotNull(resultado);
        verify(storageService).getPublicUrl(p.getImageKey());
    }

    // invalidProductIds
    @Test
    @DisplayName("Only the products whose quantity exceeds the stock are reported")
    void getCartByCustomer_exceedsStock_returnsOnlyThoseIds() {
        // Arrange
        Customer c = fakeCustomer();
        Cart cart = fakeCart(car -> car.setCustomer(c));
        addCartItem(cart, fakeProduct(p -> p.setId(1L)), 3);   // 10 in stock: valid
        addCartItem(cart, fakeProduct(p -> p.setId(2L)), 3);   // 1 in stock: invalid
        addCartItem(cart, fakeProduct(p -> p.setId(3L)), 1);   // no row: stock 0
        ProductStock first = stockRow(1L, 10L);
        ProductStock second = stockRow(2L, 1L);

        when(cartRepository.findByCustomerWithItems(c)).thenReturn(Optional.of(cart));
        when(virtualCodeRepository.findStockByProductIdsAndStatus(List.of(1L, 2L, 3L), AVAILABLE))
                .thenReturn(List.of(first, second));

        // Act
        CartResponse result = cartService.getCartByCustomer(c);

        // Assert
        assertEquals(List.of(2L, 3L), result.invalidProductIds());
    }

    @Test
    @DisplayName("A quantity equal to the stock is valid")
    void getCartByCustomer_quantityEqualToStock_noInvalidIds() {
        // Arrange
        Customer c = fakeCustomer();
        Cart cart = fakeCart(car -> car.setCustomer(c));
        addCartItem(cart, fakeProduct(p -> p.setId(1L)), 5);
        ProductStock row = stockRow(1L, 5L);

        when(cartRepository.findByCustomerWithItems(c)).thenReturn(Optional.of(cart));
        when(virtualCodeRepository.findStockByProductIdsAndStatus(List.of(1L), AVAILABLE))
                .thenReturn(List.of(row));

        // Act + Assert
        assertTrue(cartService.getCartByCustomer(c).invalidProductIds().isEmpty());
    }

    @Test
    @DisplayName("An inactive product is invalid even if it has stock")
    void getCartByCustomer_inactiveProduct_isInvalid() {
        // Arrange
        Customer c = fakeCustomer();
        Cart cart = fakeCart(car -> car.setCustomer(c));
        addCartItem(cart, fakeProduct(p -> {p.setId(1L); p.setActive(false);}), 1);
        ProductStock row = stockRow(1L, 10L);

        when(cartRepository.findByCustomerWithItems(c)).thenReturn(Optional.of(cart));
        when(virtualCodeRepository.findStockByProductIdsAndStatus(List.of(1L), AVAILABLE))
                .thenReturn(List.of(row));

        // Act + Assert
        assertEquals(List.of(1L), cartService.getCartByCustomer(c).invalidProductIds());
    }

    @Test
    @DisplayName("An empty cart does not query the stock")
    void getCartByCustomer_emptyCart_doesNotQueryStock() {
        // Arrange
        Customer c = fakeCustomer();
        Cart cart = fakeCart(car -> car.setCustomer(c));
        when(cartRepository.findByCustomerWithItems(c)).thenReturn(Optional.of(cart));

        // Act + Assert
        assertTrue(cartService.getCartByCustomer(c).invalidProductIds().isEmpty());
        verifyNoInteractions(virtualCodeRepository);
    }

    private ProductStock stockRow(Long productId, Long total) {
        ProductStock row = mock(ProductStock.class);
        when(row.getProductId()).thenReturn(productId);
        when(row.getTotal()).thenReturn(total);
        return row;
    }
}