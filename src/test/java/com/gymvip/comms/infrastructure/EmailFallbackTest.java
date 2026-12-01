package com.gymvip.comms.infrastructure;

import com.gymvip.comms.domain.EmailDispatchRejectedException;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@SuppressWarnings("unchecked")
class EmailFallbackTest {
    private static final Map<String, Object> VARIABLES = Map.of("code", "012345", "idempotencyKey", "fixture-1");
    private HttpClient http;
    private HttpResponse<String> response;
    private JavaMailSenderImpl javaMail;
    private SmtpEmailSender smtp;
    private EmailConfig config;

    @BeforeEach
    void setup() throws Exception {
        http = mock(HttpClient.class);
        response = mock(HttpResponse.class);
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);
        javaMail = mock(JavaMailSenderImpl.class);
        when(javaMail.getJavaMailProperties()).thenReturn(new Properties());
        when(javaMail.createMimeMessage()).thenAnswer(call -> new MimeMessage(Session.getInstance(new Properties())));
        smtp = new SmtpEmailSender("smtp.example.test", "587", "fixture-user", "fixture-password",
                "notifications@fixture.org", "true", false, javaMail);
        config = new EmailConfig();
        ReflectionTestUtils.setField(config, "environment", new MockEnvironment());
    }

    @Test
    void knownConnectionRefusalFallsBackAndPreservesCodeAndRecipient() throws Exception {
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenThrow(new ConnectException("private provider data"));
        assertTrue(send(routing("smtp")).startsWith("smtp-"));
        var sent = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        verify(javaMail).send(sent.capture());
        assertEquals("qa@example.test", sent.getValue().getAllRecipients()[0].toString());
        assertTrue(sent.getValue().getContent().toString().contains("012345"));
        assertFalse(sent.getValue().getContent().toString().contains("fixture-1"));
    }

    @Test
    void acceptedResendStopsAtThePrimaryProvider() {
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("{\"id\":\"resend-receipt\"}");
        assertEquals("resend-receipt", send(routing("smtp")));
        verify(javaMail, never()).send(any(MimeMessage.class));
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 409, 500, 503})
    void ambiguousResponsesNeverFallBack(int status) {
        when(response.statusCode()).thenReturn(status);
        var failure = assertThrows(IllegalStateException.class, () -> send(routing("smtp")));
        assertFalse(failure instanceof EmailDispatchRejectedException);
        verify(javaMail, never()).send(any(MimeMessage.class));
    }

    @ParameterizedTest
    @ValueSource(ints = {422, 429})
    void definitiveRejectionsCannotBypassValidationAndRateLimits(int status) {
        when(response.statusCode()).thenReturn(status);
        var failure = assertThrows(EmailDispatchRejectedException.class, () -> send(routing("smtp")));
        assertFalse(failure.reason().fallbackEligible());
        verify(javaMail, never()).send(any(MimeMessage.class));
    }

    @Test
    void successfulResponseMissingReceiptLeavesAcceptanceUnknown() {
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("{\"status\":\"queued\"}");
        var failure = assertThrows(IllegalStateException.class, () -> send(routing("smtp")));
        assertFalse(failure instanceof EmailDispatchRejectedException);
        verify(javaMail, never()).send(any(MimeMessage.class));
    }

    @Test
    void unknownTimeoutNeverReachesSmtp() throws Exception {
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenThrow(new HttpTimeoutException("private provider data"));
        var failure = assertThrows(IllegalStateException.class, () -> send(routing("smtp")));
        assertFalse(failure instanceof EmailDispatchRejectedException);
        assertFalse(failure.getMessage().contains("private"));
        verify(javaMail, never()).send(any(MimeMessage.class));
    }

    @Test
    void configuredSmtpIsNotUsedWithoutExplicitOptIn() {
        when(response.statusCode()).thenReturn(401);
        assertThrows(EmailDispatchRejectedException.class, () -> send(routing("none")));
        verify(javaMail, never()).send(any(MimeMessage.class));
    }

    @Test
    void bothProvidersRejectWithoutExposingCredentialsOrRetrying() {
        when(response.statusCode()).thenReturn(403);
        doThrow(new MailAuthenticationException("fixture-password and qa@example.test"))
                .when(javaMail).send(any(MimeMessage.class));
        var failure = assertThrows(EmailDispatchRejectedException.class, () -> send(routing("smtp")));
        assertEquals(EmailDispatchRejectedException.Reason.PROVIDER_AUTHORIZATION, failure.reason());
        assertFalse(failure.getMessage().contains("fixture-password"));
        assertFalse(failure.getMessage().contains("qa@example.test"));
        verify(javaMail).send(any(MimeMessage.class));
    }

    @Test
    void demoRequiresItsProfileAndLoopbackAndRejectsRealRecipients() {
        var loopback = new SmtpEmailSender("127.0.0.1", "1025", "", "",
                "demo@example.test", "false", true, javaMail);
        var remote = new SmtpEmailSender("example.test", "1025", "", "",
                "demo@example.test", "false", true, new JavaMailSenderImpl());
        assertFalse(remote.isDemoConfigured());
        var demoEnv = new MockEnvironment();
        demoEnv.setActiveProfiles("mailpit-demo");
        var resend = new ResendEmailSender("fixture-token", "notifications@fixture.org", http);
        var simulation = new SimulationEmailSender();
        assertThrows(EmailDispatchRejectedException.class,
                () -> send(config.primaryEmailSender("demo", "smtp", "none", resend, simulation, loopback)));
        ReflectionTestUtils.setField(config, "environment", demoEnv);
        var demo = config.primaryEmailSender("demo", "smtp", "none", resend, simulation, loopback);
        assertEquals("SANDBOX", demo.channelStatus().get("effectiveMode"));
        assertThrows(EmailDispatchRejectedException.class,
                () -> demo.sendEmail("someone@fixture.org", "Test", "account_email_change", VARIABLES));
        assertTrue(send(demo).startsWith("smtp-"));
        verifyNoInteractions(http);
        verify(javaMail).send(any(MimeMessage.class));
        demoEnv.setActiveProfiles("mailpit-demo", "production");
        assertThrows(EmailDispatchRejectedException.class,
                () -> send(config.primaryEmailSender("demo", "smtp", "none", resend, simulation, loopback)));
    }

    private EmailConfig.EmailRouting routing(String fallback) {
        return config.primaryEmailSender("production", "resend", fallback,
                new ResendEmailSender("fixture-token", "notifications@fixture.org", http),
                new SimulationEmailSender(), smtp);
    }

    private String send(EmailConfig.EmailRouting routing) {
        return routing.sendEmail("qa@example.test", "Confirmación", "account_email_change", VARIABLES);
    }
}
