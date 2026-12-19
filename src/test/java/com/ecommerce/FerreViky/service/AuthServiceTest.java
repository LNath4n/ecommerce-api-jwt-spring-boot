package com.ecommerce.FerreViky.service;

import com.ecommerce.FerreViky.jwt.JwtService;
import com.ecommerce.FerreViky.dto.dtos.customer.CustomerDTO.AuthResponse;
import com.ecommerce.FerreViky.dto.dtos.customer.CustomerDTO.CustomerCreatedResponse;
import com.ecommerce.FerreViky.dto.dtos.customer.CustomerDTO.CustomerLoginRequest;
import com.ecommerce.FerreViky.exceptions.cart.CartExceptions;
import com.ecommerce.FerreViky.exceptions.customer.CustomerExceptions.*;
import com.ecommerce.FerreViky.mapper.customer.CustomerMapper;
import com.ecommerce.FerreViky.models.Cart;
import com.ecommerce.FerreViky.models.Customer;
import com.ecommerce.FerreViky.repository.CartRepository;
import com.ecommerce.FerreViky.repository.CustomerRepository;
import com.ecommerce.FerreViky.utils.EmailLanguage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("AuthService - Unit tests")
class AuthServiceTest {

    @Mock private CustomerRepository customerRepository;
    @Mock private JwtService jwtService;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private AuthenticationManager authenticationManager;
    @Mock private CustomerMapper customerMappers;
    @Mock private CartRepository cartRepository;
    @Mock private VerificationTokenService verificationTokenService;
    @Mock private EmailService emailService;
    @Mock
    private PasswordResetTokenService passwordResetTokenService;

    @InjectMocks
    private AuthService authService;

    @AfterEach
    void cleanUpTransactionSynchronization() {
        //Ejecuta despues de cada transaccion
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    // Helper

    private Customer customer(Long id, String email, boolean verified) {
        Customer c = new Customer();
        c.setId(id);
        c.setEmail(email);
        c.setActive(true);
        c.setEmailVerified(verified);
        return c;
    }

    // login()

    @Test
    @DisplayName("When logging in with valid credentials and a verified email, it returns an AuthResponse with the token")
    void login_validCredentials_returnsToken() {
        // Given
        CustomerLoginRequest dto = new CustomerLoginRequest("tilin@gmail.com", "secreto123");
        Customer customer = customer(1L, dto.email(), true);

        when(customerRepository.findByEmail(dto.email())).thenReturn(Optional.of(customer));
        when(jwtService.getToken(customer)).thenReturn("jwt-token-fake");

        // When
        AuthResponse response = authService.login(dto);

        // Then
        assertNotNull(response);
        assertEquals("jwt-token-fake", response.token());

        verify(authenticationManager).authenticate(
                new UsernamePasswordAuthenticationToken(dto.email(), dto.password())
        );
        verify(customerRepository).findByEmail(dto.email());
        verify(jwtService).getToken(customer);
    }

    @Test
    @DisplayName("When logging in with invalid credentials, it throws BadCredentialsException and does not query the repository")
    void login_invalidCredentials_throwsBadCredentials() {
        // Given
        CustomerLoginRequest dto = new CustomerLoginRequest("tilin@gmail.com", "passwordMal");

        doThrow(new BadCredentialsException("Bad credentials"))
                .when(authenticationManager)
                .authenticate(any(UsernamePasswordAuthenticationToken.class));

        // When / Then
        assertThrows(BadCredentialsException.class, () -> authService.login(dto));

        verify(customerRepository, never()).findByEmail(any());
        verify(jwtService, never()).getToken(any());
    }

    @Test
    @DisplayName("When logging in with valid credentials but the customer is not in the repository, it throws CustomerNotFoundException and does not generate a token")
    void login_customerNotFound_throwsCustomerNotFound() {
        // Arrange
        CustomerLoginRequest dto = new CustomerLoginRequest("tilin@gmail.com", "secreto123");
        when(customerRepository.findByEmail(dto.email())).thenReturn(Optional.empty());

        // Act + Assert
        assertThrows(CustomerNotFoundException.class, () -> authService.login(dto));
        verify(authenticationManager).authenticate(any(UsernamePasswordAuthenticationToken.class));
        verifyNoInteractions(jwtService);
    }

    @Test
    @DisplayName("When logging in with valid credentials but an unverified email, it throws EmailNotVerifiedException and does not generate a token")
    void login_emailNotVerified_throwsEmailNotVerified() {
        // Given
        CustomerLoginRequest dto = new CustomerLoginRequest("tilin@gmail.com", "secreto123");
        when(customerRepository.findByEmail(dto.email()))
                .thenReturn(Optional.of(customer(1L, dto.email(), false)));

        // When / Then
        assertThrows(EmailNotVerifiedException.class, () -> authService.login(dto));
        verifyNoInteractions(jwtService);
    }

    @Test
    @DisplayName("When logging in, the email is normalized (trimmed and lowercase) before authenticating and querying")
    void login_emailWithSpacesAndUppercase_isNormalized() {
        // Given
        CustomerLoginRequest dto = new CustomerLoginRequest("  Tilin@Gmail.COM ", "secreto123");
        Customer customer = customer(1L, "tilin@gmail.com", true);

        when(customerRepository.findByEmail("tilin@gmail.com")).thenReturn(Optional.of(customer));
        when(jwtService.getToken(customer)).thenReturn("jwt-token-fake");

        // When
        AuthResponse response = authService.login(dto);

        // Then
        assertEquals("jwt-token-fake", response.token());
        verify(authenticationManager).authenticate(
                new UsernamePasswordAuthenticationToken("tilin@gmail.com", "secreto123")
        );
        verify(customerRepository).findByEmail("tilin@gmail.com");
    }

    // registerCustomer()

    @Test
    @DisplayName("When registering a customer with a new email, it is saved with their cart, a verification email is sent and no token is returned")
    void registerCustomer_emailNotRegistered_savesCustomerAndCartAndSendsEmail() {
        // Given
        CustomerLoginRequest dto = new CustomerLoginRequest("nuevo@mail.com", "pass123");

        Customer customerSinId = new Customer();
        customerSinId.setEmail(dto.email());

        Customer customerConId = new Customer();
        customerConId.setId(99L);
        customerConId.setEmail(dto.email());

        CustomerCreatedResponse expected = new CustomerCreatedResponse(dto.email());

        when(customerRepository.existsByEmail(dto.email())).thenReturn(false);
        when(customerMappers.fromLoginRequest(dto)).thenReturn(customerSinId);
        when(passwordEncoder.encode(dto.password())).thenReturn("encoded-pass");
        when(customerRepository.saveAndFlush(customerSinId)).thenReturn(customerConId);
        when(cartRepository.saveAndFlush(any(Cart.class))).thenAnswer(inv -> inv.getArgument(0));
        when(customerMappers.toCustomerCreatedResponse(customerConId)).thenReturn(expected);
        when(verificationTokenService.create(99L)).thenReturn("raw-token");   // <- aquí, antes del When

        // When
        CustomerCreatedResponse response = authService.registerCustomer(dto, EmailLanguage.ES);

        // Then
        assertEquals(expected, response);

        verify(passwordEncoder).encode(dto.password());
        verify(customerRepository).saveAndFlush(customerSinId);

        ArgumentCaptor<Cart> carritoCaptor = ArgumentCaptor.forClass(Cart.class);
        verify(cartRepository).saveAndFlush(carritoCaptor.capture());
        Cart cartGuardado = carritoCaptor.getValue();
        assertEquals(customerConId, cartGuardado.getCustomer());
        assertNotNull(cartGuardado.getCreatedAt());

        verify(emailService).sendVerificationEmail(dto.email(), "raw-token", EmailLanguage.ES);
        verifyNoInteractions(jwtService);
    }

    @Test
    @DisplayName("When registering a customer with an email that already exists, it throws EmailAlreadyExistsException and saves nothing")
    void registerCustomer_emailAlreadyExists_throwsEmailAlreadyExists() {
        // Given
        CustomerLoginRequest dto = new CustomerLoginRequest("existente@mail.com", "cualquierpass");

        when(customerRepository.existsByEmail(dto.email())).thenReturn(true);

        // When / Then
        assertThrows(EmailAlreadyExistsException.class,
                () -> authService.registerCustomer(dto, EmailLanguage.EN));

        verify(customerRepository).existsByEmail(dto.email());
        verify(customerMappers, never()).fromLoginRequest(any());
        verify(customerRepository, never()).save(any());
        verify(cartRepository, never()).save(any());
        verifyNoInteractions(verificationTokenService, emailService);
    }

    @Test
    @DisplayName("When registering a customer and saving the cart fails, it throws CartCreationException and sends no email")
    void registerCustomer_cartSaveFails_throwsCartCreationError() {
        // Given
        CustomerLoginRequest dto = new CustomerLoginRequest("nuevo@mail.com", "pass");

        Customer customerSinId = new Customer();
        customerSinId.setEmail(dto.email());

        Customer customerConId = new Customer();
        customerConId.setId(1L);

        when(customerRepository.existsByEmail(dto.email())).thenReturn(false);
        when(customerMappers.fromLoginRequest(dto)).thenReturn(customerSinId);
        when(passwordEncoder.encode(any())).thenReturn("encoded");
        when(customerRepository.saveAndFlush(customerSinId)).thenReturn(customerConId);
        when(cartRepository.saveAndFlush(any(Cart.class)))
                .thenThrow(new RuntimeException("Error de BD"));

        // When / Then
        assertThrows(CartExceptions.CartCreationException.class,
                () -> authService.registerCustomer(dto, EmailLanguage.EN));

        verifyNoInteractions(verificationTokenService, emailService, jwtService);
    }

    @Test
    @DisplayName("When registering a customer, the password is stored encoded and never in plain text")
    void registerCustomer_storesEncodedPassword() {
        // Given
        CustomerLoginRequest dto = new CustomerLoginRequest("nuevo@mail.com", "pass123");
        Customer customer = new Customer();

        when(customerRepository.existsByEmail(dto.email())).thenReturn(false);
        when(customerMappers.fromLoginRequest(dto)).thenReturn(customer);
        when(passwordEncoder.encode("pass123")).thenReturn("HASH");
        when(customerRepository.saveAndFlush(customer)).thenReturn(customer);

        // When
        authService.registerCustomer(dto, EmailLanguage.EN);

        // Then
        assertEquals("HASH", customer.getPassword());
        assertNotEquals("pass123", customer.getPassword());
    }

    @Test
    @DisplayName("When registering a customer, the account starts with the email unverified")
    void registerCustomer_startsUnverified() {
        // Given
        CustomerLoginRequest dto = new CustomerLoginRequest("nuevo@mail.com", "pass123");
        Customer customer = new Customer();

        when(customerRepository.existsByEmail(dto.email())).thenReturn(false);
        when(customerMappers.fromLoginRequest(dto)).thenReturn(customer);
        when(passwordEncoder.encode("pass123")).thenReturn("HASH");
        when(customerRepository.saveAndFlush(customer)).thenReturn(customer);

        // When
        authService.registerCustomer(dto, EmailLanguage.EN);

        // Then
        assertFalse(customer.isEmailVerified());
    }

    @Test
    @DisplayName("When registering a customer, the email is normalized before checking and saving it")
    void registerCustomer_emailWithSpacesAndUppercase_isNormalized() {
        // Given
        CustomerLoginRequest dto = new CustomerLoginRequest("  Nuevo@Mail.COM ", "pass123");
        Customer customer = new Customer();

        when(customerRepository.existsByEmail("nuevo@mail.com")).thenReturn(false);
        when(customerMappers.fromLoginRequest(dto)).thenReturn(customer);
        when(passwordEncoder.encode("pass123")).thenReturn("HASH");
        when(customerRepository.saveAndFlush(customer)).thenReturn(customer);

        // When
        authService.registerCustomer(dto, EmailLanguage.EN);

        // Then
        assertEquals("nuevo@mail.com", customer.getEmail());
        verify(customerRepository).existsByEmail("nuevo@mail.com");
    }

    @Test
    @DisplayName("When registering an email that exists with different casing, it throws EmailAlreadyExistsException")
    void registerCustomer_existingEmailWithDifferentCase_throwsEmailAlreadyExists() {
        // Given
        CustomerLoginRequest dto = new CustomerLoginRequest("Existente@MAIL.com", "pass123");
        when(customerRepository.existsByEmail("existente@mail.com")).thenReturn(true);

        // When / Then
        assertThrows(EmailAlreadyExistsException.class,
                () -> authService.registerCustomer(dto, EmailLanguage.EN));
        verifyNoInteractions(cartRepository, jwtService, verificationTokenService, emailService);
    }

    @Test
    @DisplayName("When registering and the database rejects the email as a duplicate, it throws EmailAlreadyExistsException without creating a cart or sending an email")
    void registerCustomer_dataIntegrity_throwsEmailAlreadyExists() {
        // Given
        CustomerLoginRequest dto = new CustomerLoginRequest("nuevo@mail.com", "pass123");
        Customer customer = new Customer();

        when(customerRepository.existsByEmail(dto.email())).thenReturn(false);
        when(customerMappers.fromLoginRequest(dto)).thenReturn(customer);
        when(passwordEncoder.encode(dto.password())).thenReturn("HASH");
        when(customerRepository.saveAndFlush(customer))
                .thenThrow(new DataIntegrityViolationException("unique email"));

        // When / Then
        assertThrows(EmailAlreadyExistsException.class,
                () -> authService.registerCustomer(dto, EmailLanguage.EN));
        verifyNoInteractions(cartRepository, jwtService, verificationTokenService, emailService);
    }

    @Test
    @DisplayName("When registering a customer, the steps run in order: check email, save customer, create cart, create token, send email")
    void registerCustomer_executesStepsInOrder() {
        // Given
        CustomerLoginRequest dto = new CustomerLoginRequest("nuevo@mail.com", "pass123");
        Customer customer = new Customer();
        customer.setId(5L);

        when(customerRepository.existsByEmail(dto.email())).thenReturn(false);
        when(customerMappers.fromLoginRequest(dto)).thenReturn(customer);
        when(passwordEncoder.encode(dto.password())).thenReturn("HASH");
        when(customerRepository.saveAndFlush(customer)).thenReturn(customer);
        when(verificationTokenService.create(5L)).thenReturn("raw-token");

        // When
        authService.registerCustomer(dto, EmailLanguage.EN);

        // Then
        InOrder orden = inOrder(customerRepository, cartRepository, verificationTokenService, emailService);
        orden.verify(customerRepository).existsByEmail(dto.email());
        orden.verify(customerRepository).saveAndFlush(customer);
        orden.verify(cartRepository).saveAndFlush(any(Cart.class));
        orden.verify(verificationTokenService).create(5L);
        orden.verify(emailService).sendVerificationEmail(dto.email(), "raw-token", EmailLanguage.EN);
    }

    // verifyEmail()

    @Test
    @DisplayName("When verifying with a valid token, the customer's email is marked as verified")
    void verifyEmail_validToken_marksEmailVerified() {
        // Given
        Customer customer = customer(7L, "tilin@gmail.com", false);
        when(verificationTokenService.consume("raw-token")).thenReturn(7L);
        when(customerRepository.findById(7L)).thenReturn(Optional.of(customer));

        // When
        authService.verifyEmail("raw-token");

        // Then
        assertTrue(customer.isEmailVerified());
    }

    @Test
    @DisplayName("When verifying with an invalid or expired token, it throws InvalidVerificationTokenException and does not touch the customer")
    void verifyEmail_invalidToken_throwsInvalidToken() {
        // Given
        when(verificationTokenService.consume("bad-token"))
                .thenThrow(new InvalidVerificationTokenException());

        // When / Then
        assertThrows(InvalidVerificationTokenException.class, () -> authService.verifyEmail("bad-token"));
        verifyNoInteractions(customerRepository);
    }

    @Test
    @DisplayName("When verifying and the token's customer no longer exists, it throws InvalidVerificationTokenException")
    void verifyEmail_customerDeleted_throwsInvalidToken() {
        // Given
        when(verificationTokenService.consume("raw-token")).thenReturn(7L);
        when(customerRepository.findById(7L)).thenReturn(Optional.empty());

        // When / Then
        assertThrows(InvalidVerificationTokenException.class, () -> authService.verifyEmail("raw-token"));
    }

    // resendVerification()

    @Test
    @DisplayName("When resending to an active, unverified account, it creates a new token and sends the email in the requested language")
    void resendVerification_unverifiedAccount_sendsEmail() {
        // Given
        Customer customer = customer(3L, "tilin@gmail.com", false);
        when(customerRepository.findByEmail("tilin@gmail.com")).thenReturn(Optional.of(customer));
        when(verificationTokenService.create(3L)).thenReturn("raw-token");

        // When
        authService.resendVerification("  Tilin@Gmail.com ", EmailLanguage.ES);

        // Then
        verify(emailService).sendVerificationEmail("tilin@gmail.com", "raw-token", EmailLanguage.ES);
    }

    @Test
    @DisplayName("When resending to an already verified account, it sends nothing")
    void resendVerification_alreadyVerified_sendsNothing() {
        // Given
        when(customerRepository.findByEmail("tilin@gmail.com"))
                .thenReturn(Optional.of(customer(3L, "tilin@gmail.com", true)));

        // When
        authService.resendVerification("tilin@gmail.com", EmailLanguage.EN);

        // Then
        verifyNoInteractions(verificationTokenService, emailService);
    }

    @Test
    @DisplayName("When resending to an unknown email, it sends nothing and does not throw")
    void resendVerification_unknownEmail_sendsNothing() {
        // Given
        when(customerRepository.findByEmail("nadie@gmail.com")).thenReturn(Optional.empty());

        // When / Then
        assertDoesNotThrow(() -> authService.resendVerification("nadie@gmail.com", EmailLanguage.EN));
        verifyNoInteractions(verificationTokenService, emailService);
    }

    @Test
    @DisplayName("When resending to a deactivated account, it sends nothing")
    void resendVerification_inactiveAccount_sendsNothing() {
        // Given
        Customer customer = customer(3L, "tilin@gmail.com", false);
        customer.setActive(false);
        when(customerRepository.findByEmail("tilin@gmail.com")).thenReturn(Optional.of(customer));

        // When
        authService.resendVerification("tilin@gmail.com", EmailLanguage.EN);

        // Then
        verifyNoInteractions(verificationTokenService, emailService);
    }

    //  login()

    @Test
    @DisplayName("When logging in with valid credentials but a disabled account, it throws AccountDisabledException and does not generate a token")
    void login_disabledAccount_throwsAccountDisabled() {
        // Arrange
        CustomerLoginRequest dto = new CustomerLoginRequest("tilin@gmail.com", "secreto123");
        Customer desactivado = customer(1L, dto.email(), true);
        desactivado.setActive(false);

        when(customerRepository.findByEmail(dto.email())).thenReturn(Optional.of(desactivado));

        // Act + Assert
        assertThrows(AccountDisabledException.class, () -> authService.login(dto));
        verify(authenticationManager).authenticate(any(UsernamePasswordAuthenticationToken.class));   // first the password, then the account state
        verifyNoInteractions(jwtService);
    }

    @Test
    @DisplayName("When logging in with an account that is both disabled and unverified, the disabled check wins")
    void login_disabledAndUnverified_throwsAccountDisabledFirst() {
        // Arrange
        CustomerLoginRequest dto = new CustomerLoginRequest("tilin@gmail.com", "secreto123");
        Customer desactivadoSinVerificar = customer(1L, dto.email(), false);
        desactivadoSinVerificar.setActive(false);

        when(customerRepository.findByEmail(dto.email())).thenReturn(Optional.of(desactivadoSinVerificar));

        // Act + Assert
        assertThrows(AccountDisabledException.class, () -> authService.login(dto));   // NOT EmailNotVerifiedException
        verifyNoInteractions(jwtService);
    }

    //  registerCustomer()

    @Test
    @DisplayName("When registering inside a transaction, the verification email is not sent until the transaction commits")
    void registerCustomer_activeTransaction_sendsEmailOnlyAfterCommit() {
        // Arrange
        CustomerLoginRequest dto = new CustomerLoginRequest("nuevo@mail.com", "pass123");
        Customer customer = new Customer();
        customer.setId(5L);

        stubRegistration(dto, customer);
        when(verificationTokenService.create(5L)).thenReturn("raw-token");
        TransactionSynchronizationManager.initSynchronization();   // simulates the @Transactional

        // Act
        authService.registerCustomer(dto, EmailLanguage.ES);

        // Assert
        verifyNoInteractions(verificationTokenService, emailService);   // still inside the transaction

        commitTransaction();

        verify(emailService).sendVerificationEmail("nuevo@mail.com", "raw-token", EmailLanguage.ES);
    }

    @Test
    @DisplayName("When registering inside a transaction that rolls back, no token is created and no email is sent")
    void registerCustomer_transactionRollsBack_sendsNoEmail() {
        // Arrange
        CustomerLoginRequest dto = new CustomerLoginRequest("nuevo@mail.com", "pass123");
        Customer customer = new Customer();
        customer.setId(5L);

        stubRegistration(dto, customer);
        TransactionSynchronizationManager.initSynchronization();

        // Act
        authService.registerCustomer(dto, EmailLanguage.EN);
        rollbackTransaction();

        // Assert
        verifyNoInteractions(verificationTokenService, emailService);
    }

    //  verifyEmail()

    @Test
    @DisplayName("When verifying with a valid token, the customer is not saved explicitly (relies on the transaction's dirty checking)")
    void verifyEmail_validToken_doesNotCallSave() {
        // Arrange
        Customer customer = customer(7L, "tilin@gmail.com", false);
        when(verificationTokenService.consume("raw-token")).thenReturn(7L);
        when(customerRepository.findById(7L)).thenReturn(Optional.of(customer));

        // Act
        authService.verifyEmail("raw-token");

        // Assert
        verify(verificationTokenService).consume("raw-token");
        verify(customerRepository, never()).save(any());
        verify(customerRepository, never()).saveAndFlush(any());
    }

    //  resendVerification()

    @Test
    @DisplayName("When resending inside a transaction, the email is not sent until the transaction commits")
    void resendVerification_activeTransaction_sendsEmailOnlyAfterCommit() {
        // Arrange
        Customer customer = customer(3L, "tilin@gmail.com", false);
        when(customerRepository.findByEmail("tilin@gmail.com")).thenReturn(Optional.of(customer));
        when(verificationTokenService.create(3L)).thenReturn("raw-token");
        TransactionSynchronizationManager.initSynchronization();

        // Act
        authService.resendVerification("tilin@gmail.com", EmailLanguage.EN);

        // Assert
        verifyNoInteractions(verificationTokenService, emailService);

        commitTransaction();

        verify(emailService).sendVerificationEmail("tilin@gmail.com", "raw-token", EmailLanguage.EN);
    }

    //  requestPasswordReset()

    @Test
    @DisplayName("When requesting a reset for an active account, it creates a reset token and sends the email in the requested language")
    void requestPasswordReset_activeAccount_sendsResetEmail() {
        // Arrange
        Customer customer = customer(4L, "tilin@gmail.com", true);
        when(customerRepository.findByEmail("tilin@gmail.com")).thenReturn(Optional.of(customer));
        when(passwordResetTokenService.create(4L)).thenReturn("reset-token");

        // Act
        authService.requestPasswordReset("tilin@gmail.com", EmailLanguage.ES);

        // Assert
        verify(emailService).sendPasswordResetEmail("tilin@gmail.com", "reset-token", EmailLanguage.ES);
        verifyNoInteractions(verificationTokenService);   // the reset flow must not use the verification tokens
    }

    @Test
    @DisplayName("When requesting a reset for an unknown email, it sends nothing and does not throw")
    void requestPasswordReset_unknownEmail_sendsNothing() {
        // Arrange
        when(customerRepository.findByEmail("nadie@gmail.com")).thenReturn(Optional.empty());

        // Act + Assert
        assertDoesNotThrow(() -> authService.requestPasswordReset("nadie@gmail.com", EmailLanguage.EN));
        verifyNoInteractions(passwordResetTokenService, emailService);   // same silent behavior, so the email is not revealed
    }

    @Test
    @DisplayName("When requesting a reset for a deactivated account, it sends nothing")
    void requestPasswordReset_inactiveAccount_sendsNothing() {
        // Arrange
        Customer customer = customer(4L, "tilin@gmail.com", true);
        customer.setActive(false);
        when(customerRepository.findByEmail("tilin@gmail.com")).thenReturn(Optional.of(customer));

        // Act
        authService.requestPasswordReset("tilin@gmail.com", EmailLanguage.EN);

        // Assert
        verifyNoInteractions(passwordResetTokenService, emailService);
    }

    @Test
    @DisplayName("When requesting a reset, the email is normalized (trimmed and lowercase) before the lookup")
    void requestPasswordReset_emailWithSpacesAndUppercase_isNormalized() {
        // Arrange
        Customer customer = customer(4L, "tilin@gmail.com", true);
        when(customerRepository.findByEmail("tilin@gmail.com")).thenReturn(Optional.of(customer));
        when(passwordResetTokenService.create(4L)).thenReturn("reset-token");

        // Act
        authService.requestPasswordReset("  Tilin@Gmail.COM ", EmailLanguage.EN);

        // Assert
        verify(customerRepository).findByEmail("tilin@gmail.com");
        verify(emailService).sendPasswordResetEmail("tilin@gmail.com", "reset-token", EmailLanguage.EN);
    }

    @Test
    @DisplayName("When requesting a reset for an active account with an unverified email, the reset email is still sent")
    void requestPasswordReset_unverifiedButActiveAccount_sendsResetEmail() {
        // Arrange
        Customer sinVerificar = customer(4L, "tilin@gmail.com", false);   // the reset only filters by active, not by verified
        when(customerRepository.findByEmail("tilin@gmail.com")).thenReturn(Optional.of(sinVerificar));
        when(passwordResetTokenService.create(4L)).thenReturn("reset-token");

        // Act
        authService.requestPasswordReset("tilin@gmail.com", EmailLanguage.EN);

        // Assert
        verify(emailService).sendPasswordResetEmail("tilin@gmail.com", "reset-token", EmailLanguage.EN);
    }

    @Test
    @DisplayName("When requesting a reset with a null email, it sends nothing and does not throw")
    void requestPasswordReset_nullEmail_sendsNothing() {
        // Arrange
        when(customerRepository.findByEmail(null)).thenReturn(Optional.empty());

        // Act + Assert
        assertDoesNotThrow(() -> authService.requestPasswordReset(null, EmailLanguage.EN));
        verifyNoInteractions(passwordResetTokenService, emailService);
    }

    //  resetPassword()

    @Test
    @DisplayName("When resetting with a valid token and without closing sessions, the password is replaced by the encoded one and the token version is kept")
    void resetPassword_validTokenWithoutClosingSessions_replacesPasswordKeepsVersion() {
        // Arrange
        Customer customer = customer(7L, "tilin@gmail.com", true);
        customer.setPassword("OLD-HASH");
        customer.setTokenVersion(3);

        when(passwordResetTokenService.consume("raw-token")).thenReturn(7L);
        when(customerRepository.findById(7L)).thenReturn(Optional.of(customer));
        when(passwordEncoder.encode("nueva123")).thenReturn("NEW-HASH");

        // Act
        authService.resetPassword("raw-token", "nueva123", false);

        // Assert
        assertEquals("NEW-HASH", customer.getPassword());
        assertEquals(3, customer.getTokenVersion());   // old JWTs keep working
        verifyNoInteractions(verificationTokenService);
    }

    @Test
    @DisplayName("When resetting and closing sessions, the token version is incremented by one so old JWTs stop working")
    void resetPassword_closeSessions_incrementsTokenVersion() {
        // Arrange
        Customer customer = customer(7L, "tilin@gmail.com", true);
        customer.setPassword("OLD-HASH");
        customer.setTokenVersion(3);

        when(passwordResetTokenService.consume("raw-token")).thenReturn(7L);
        when(customerRepository.findById(7L)).thenReturn(Optional.of(customer));
        when(passwordEncoder.encode("nueva123")).thenReturn("NEW-HASH");

        // Act
        authService.resetPassword("raw-token", "nueva123", true);

        // Assert
        assertEquals(4, customer.getTokenVersion());   // exactly +1, not reset to 0 or +2
        assertEquals("NEW-HASH", customer.getPassword());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("When resetting the password, it is stored encoded and never in plain text, whether or not sessions are closed")
    void resetPassword_anyCloseSessionsValue_storesEncodedPassword(boolean closeSessions) {
        // Arrange
        Customer customer = customer(7L, "tilin@gmail.com", true);
        customer.setTokenVersion(0);

        when(passwordResetTokenService.consume("raw-token")).thenReturn(7L);
        when(customerRepository.findById(7L)).thenReturn(Optional.of(customer));
        when(passwordEncoder.encode("nueva123")).thenReturn("NEW-HASH");

        // Act
        authService.resetPassword("raw-token", "nueva123", closeSessions);

        // Assert
        assertEquals("NEW-HASH", customer.getPassword());
        assertNotEquals("nueva123", customer.getPassword());
        verify(passwordEncoder).encode("nueva123");
    }

    @Test
    @DisplayName("When resetting with an invalid or expired token, it throws InvalidVerificationTokenException and touches nothing else")
    void resetPassword_invalidToken_throwsInvalidToken() {
        // Arrange
        when(passwordResetTokenService.consume("bad-token"))
                .thenThrow(new InvalidVerificationTokenException());

        // Act + Assert
        assertThrows(InvalidVerificationTokenException.class,
                () -> authService.resetPassword("bad-token", "nueva123", true));
        verifyNoInteractions(customerRepository, passwordEncoder);
    }

    @Test
    @DisplayName("When resetting and the token's customer no longer exists, it throws InvalidVerificationTokenException without encoding the password")
    void resetPassword_customerDeleted_throwsInvalidToken() {
        // Arrange
        when(passwordResetTokenService.consume("raw-token")).thenReturn(7L);
        when(customerRepository.findById(7L)).thenReturn(Optional.empty());

        // Act + Assert
        assertThrows(InvalidVerificationTokenException.class,
                () -> authService.resetPassword("raw-token", "nueva123", false));
        verifyNoInteractions(passwordEncoder);
    }

    @Test
    @DisplayName("When resetting for a deactivated customer, it throws InvalidVerificationTokenException and changes neither the password nor the sessions")
    void resetPassword_inactiveCustomer_throwsInvalidTokenAndChangesNothing() {
        // Arrange
        Customer desactivado = customer(7L, "tilin@gmail.com", true);
        desactivado.setActive(false);
        desactivado.setPassword("OLD-HASH");
        desactivado.setTokenVersion(3);

        when(passwordResetTokenService.consume("raw-token")).thenReturn(7L);
        when(customerRepository.findById(7L)).thenReturn(Optional.of(desactivado));

        // Act + Assert
        assertThrows(InvalidVerificationTokenException.class,
                () -> authService.resetPassword("raw-token", "nueva123", true));   // even asking to close sessions
        assertEquals("OLD-HASH", desactivado.getPassword());
        assertEquals(3, desactivado.getTokenVersion());
        verifyNoInteractions(passwordEncoder);
    }

    //  helpers

    private void stubRegistration(CustomerLoginRequest dto, Customer customer) {
        when(customerRepository.existsByEmail(dto.email())).thenReturn(false);
        when(customerMappers.fromLoginRequest(dto)).thenReturn(customer);
        when(passwordEncoder.encode(dto.password())).thenReturn("HASH");
        when(customerRepository.saveAndFlush(customer)).thenReturn(customer);
    }

    private void commitTransaction() {
        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            sync.afterCommit();
        }
    }

    private void rollbackTransaction() {
        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        }
    }
}