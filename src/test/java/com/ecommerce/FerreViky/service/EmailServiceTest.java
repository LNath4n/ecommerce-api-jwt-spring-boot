package com.ecommerce.FerreViky.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.ecommerce.FerreViky.utils.EmailLanguage;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

@ExtendWith(MockitoExtension.class)
@DisplayName("EmailService - Unit tests")
class EmailServiceTest {

    private static final String FROM = "no-reply@ferreviky.com";
    private static final String BASE_URL = "https://ferreviky.com";
    private static final long RESET_TTL_MINUTES = 30;

    @Mock
    private JavaMailSender mailSender;

    // Se construye a mano en setUp (recibe valores de @Value), por eso no lleva @InjectMocks
    private EmailService emailService;

    @BeforeEach
    void setUp() {
        emailService = new EmailService(mailSender, FROM, BASE_URL, RESET_TTL_MINUTES);
    }

    //  sendVerificationEmail

    @Test
    @DisplayName("When sending the verification email in Spanish, it is addressed to the customer with Spanish subject and text")
    void sendVerificationEmail_spanish_hasSpanishContent() throws Exception {
        // Arrange
        stubMimeMessage();

        // Act
        emailService.sendVerificationEmail("juan@gmail.com", "TOKEN-1", EmailLanguage.ES);

        // Assert
        MimeMessage sent = sentMessage();
        assertEquals("Verifica tu correo - Ecommerce", sent.getSubject());
        assertEquals("juan@gmail.com", sent.getRecipients(Message.RecipientType.TO)[0].toString());
        assertEquals(FROM, sent.getFrom()[0].toString());

        String html = htmlOf(sent);
        assertTrue(html.contains("Gracias por registrarte"));
        assertTrue(html.contains("Verificar correo"));
        assertTrue(html.contains("El enlace vence en 24 horas"));
    }

    @Test
    @DisplayName("When sending the verification email in English, it has English subject and text")
    void sendVerificationEmail_english_hasEnglishContent() throws Exception {
        // Arrange
        stubMimeMessage();

        // Act
        emailService.sendVerificationEmail("juan@gmail.com", "TOKEN-1", EmailLanguage.EN);

        // Assert
        MimeMessage sent = sentMessage();
        assertEquals("Verify your email - Ecommerce", sent.getSubject());

        String html = htmlOf(sent);
        assertTrue(html.contains("Thanks for signing up"));
        assertTrue(html.contains("Verify email"));
        assertTrue(html.contains("This link expires in 24 hours"));
    }

    @Test
    @DisplayName("When sending the verification email, the link points to the frontend verify-email page with the token")
    void sendVerificationEmail_containsVerificationLink() throws Exception {
        // Arrange
        stubMimeMessage();
        String expectedLink = BASE_URL + "/verify-email?token=TOKEN-1";

        // Act
        emailService.sendVerificationEmail("juan@gmail.com", "TOKEN-1", EmailLanguage.ES);

        // Assert
        String html = htmlOf(sentMessage());
        assertEquals(3, countOccurrences(html, expectedLink));   // botón, enlace de respaldo y su texto
    }

    @Test
    @DisplayName("When the language is null, the verification email is written in English")
    void sendVerificationEmail_nullLanguage_defaultsToEnglish() throws Exception {
        // Arrange
        stubMimeMessage();

        // Act
        emailService.sendVerificationEmail("juan@gmail.com", "TOKEN-1", null);

        // Assert
        assertEquals("Verify your email - Ecommerce", sentMessage().getSubject());
    }

    @Test
    @DisplayName("When sending an email, the content is HTML")
    void sendVerificationEmail_contentIsHtml() throws Exception {
        // Arrange
        stubMimeMessage();

        // Act
        emailService.sendVerificationEmail("juan@gmail.com", "TOKEN-1", EmailLanguage.ES);

        // Assert
        assertTrue(sentMessage().getDataHandler().getContentType().startsWith("text/html"));
    }

    //  sendPasswordResetEmail

    @Test
    @DisplayName("When sending the password reset email in Spanish, it has Spanish subject, text and the configured expiration minutes")
    void sendPasswordResetEmail_spanish_hasSpanishContent() throws Exception {
        // Arrange
        stubMimeMessage();

        // Act
        emailService.sendPasswordResetEmail("juan@gmail.com", "TOKEN-2", EmailLanguage.ES);

        // Assert
        MimeMessage sent = sentMessage();
        assertEquals("Restablece tu contraseña - Ecommerce", sent.getSubject());
        assertEquals("juan@gmail.com", sent.getRecipients(Message.RecipientType.TO)[0].toString());
        assertEquals(FROM, sent.getFrom()[0].toString());

        String html = htmlOf(sent);
        assertTrue(html.contains("Recibimos una solicitud"));
        assertTrue(html.contains("El enlace vence en 30 minutos"));
    }

    @Test
    @DisplayName("When sending the password reset email in English, it has English subject, text and the configured expiration minutes")
    void sendPasswordResetEmail_english_hasEnglishContent() throws Exception {
        // Arrange
        stubMimeMessage();

        // Act
        emailService.sendPasswordResetEmail("juan@gmail.com", "TOKEN-2", EmailLanguage.EN);

        // Assert
        MimeMessage sent = sentMessage();
        assertEquals("Reset your password - Ecommerce", sent.getSubject());

        String html = htmlOf(sent);
        assertTrue(html.contains("We received a request"));
        assertTrue(html.contains("This link expires in 30 minutes"));
    }

    @Test
    @DisplayName("When sending the password reset email, the link points to the frontend reset-password page with the token")
    void sendPasswordResetEmail_containsResetLink() throws Exception {
        // Arrange
        stubMimeMessage();
        String expectedLink = BASE_URL + "/reset-password?token=TOKEN-2";

        // Act
        emailService.sendPasswordResetEmail("juan@gmail.com", "TOKEN-2", EmailLanguage.EN);

        // Assert
        String html = htmlOf(sentMessage());
        assertEquals(3, countOccurrences(html, expectedLink));
    }

    //  fallos: el correo nunca debe tumbar la operación que lo disparó

    @ParameterizedTest
    @EnumSource(EmailLanguage.class)
    @DisplayName("When the mail server fails, the verification email does not throw")
    void sendVerificationEmail_sendFails_doesNotThrow(EmailLanguage language) {
        // Arrange
        stubMimeMessage();
        doThrow(new MailSendException("SMTP caído")).when(mailSender).send(any(MimeMessage.class));

        // Act + Assert
        assertDoesNotThrow(() -> emailService.sendVerificationEmail("juan@gmail.com", "TOKEN-1", language));
    }

    @ParameterizedTest
    @EnumSource(EmailLanguage.class)
    @DisplayName("When the mail server fails, the password reset email does not throw")
    void sendPasswordResetEmail_sendFails_doesNotThrow(EmailLanguage language) {
        // Arrange
        stubMimeMessage();
        doThrow(new MailSendException("SMTP caído")).when(mailSender).send(any(MimeMessage.class));

        // Act + Assert
        assertDoesNotThrow(() -> emailService.sendPasswordResetEmail("juan@gmail.com", "TOKEN-2", language));
    }

    @Test
    @DisplayName("When the message cannot even be created, it does not throw and nothing is sent")
    void sendEmail_createMessageFails_doesNotThrowAndDoesNotSend() {
        // Arrange
        when(mailSender.createMimeMessage()).thenThrow(new IllegalStateException("sin configuración de correo"));

        // Act + Assert
        assertDoesNotThrow(() -> emailService.sendVerificationEmail("juan@gmail.com", "TOKEN-1", EmailLanguage.ES));
        verify(mailSender, never()).send(any(MimeMessage.class));
    }

    @Test
    @DisplayName("When the recipient address is invalid, it does not throw and nothing is sent")
    void sendEmail_invalidRecipient_doesNotThrowAndDoesNotSend() {
        // Arrange
        stubMimeMessage();

        // Act + Assert
        assertDoesNotThrow(() -> emailService.sendPasswordResetEmail("correo@@invalido", "TOKEN-2", EmailLanguage.ES));
        verify(mailSender, never()).send(any(MimeMessage.class));
    }

    //  helpers

    /** Un MimeMessage real (sin servidor): así se pueden leer asunto, destinatario y HTML. */
    private void stubMimeMessage() {
        when(mailSender.createMimeMessage()).thenReturn(new MimeMessage((Session) null));
    }

    /** El mensaje que el service le pasó a mailSender.send(...). */
    private MimeMessage sentMessage() {
        ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailSender).send(captor.capture());
        return captor.getValue();
    }

    private String htmlOf(MimeMessage message) throws Exception {
        return (String) message.getContent();
    }

    private int countOccurrences(String text, String part) {
        int count = 0;
        for (int i = text.indexOf(part); i >= 0; i = text.indexOf(part, i + part.length())) count++;
        return count;
    }
}