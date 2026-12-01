package com.gymvip.comms.infrastructure;

import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ResendSecurityEmailTest {

    @Test
    void activationIncludesRegisteredEmailTemporaryPasswordAndSafeButton() {
        var sender = new ResendEmailSender("fixture", "VIP CENTER FIT <onboarding@resend.dev>");
        String html = sender.renderContent("account_activation", Map.of(
                "username", "qa@example.test",
                "temporaryPassword", "TemporalQa123!",
                "link", "http://127.0.0.1:5173/activar-cuenta#token=qa&test=1"
        ));
        assertTrue(html.contains("Activar mi cuenta"));
        assertTrue(html.contains("qa@example.test"));
        assertTrue(html.contains("TemporalQa123!"));
        assertTrue(html.contains("24 horas"));
        assertTrue(html.contains("&amp;test=1"));
    }

    @Test
    void approvedCompanyReceivesAnActivationLinkWithoutAReusablePassword() {
        var sender = new ResendEmailSender("fixture", "test@example.test");
        String html = sender.renderContent("company_activation", Map.of(
                "companyName", "Gimnasio <Sede>",
                "link", "https://example.test/activar-empresa#token=fixture&source=email",
                "temporaryPassword", "do-not-render"
        ));
        assertTrue(html.contains("Activa tu acceso empresarial"));
        assertTrue(html.contains("Activar mi cuenta"));
        assertTrue(html.contains("https://example.test/activar-empresa#token=fixture&amp;source=email"));
        assertFalse(html.contains("do-not-render"));
        assertFalse(html.contains("Gimnasio <Sede>"));
    }

    @Test
    void firstAccessAndSignupMessagesRenderWithoutActivationLinks() {
        var sender = new ResendEmailSender("fixture", "test@example.test");
        var credentials = Map.<String, Object>of("username", "socio@example.test",
                "temporaryPassword", "QA<Temporal>123!", "idempotencyKey", "private-key");
        for (String template : new String[]{"company_temporary_password", "member_signup_password"}) {
            String html = sender.renderContent(template, credentials);
            assertTrue(html.contains("QA&lt;Temporal&gt;123!"));
            assertFalse(html.contains("href="));
            assertFalse(html.contains("private-key"));
        }
        String html = sender.renderContent("member_signup_code", Map.of("code", "012345"));
        assertTrue(html.contains("012345"));
        assertFalse(html.contains("href="));
    }

    @Test
    void passwordChangedNeverIncludesPasswordOrTokenEvenIfVariablesContainThem() {
        var sender = new ResendEmailSender("fixture", "test@example.test");
        String html = sender.renderContent("password_changed", Map.of(
                "newPassword", "never-expose-this",
                "token", "private-token",
                "temporaryPassword", "another-secret"
        ));
        assertFalse(html.contains("never-expose-this"));
        assertFalse(html.contains("private-token"));
        assertFalse(html.contains("another-secret"));
        assertTrue(html.contains("sesiones anteriores se cerraron"));
    }

    @Test
    void executableLinksAreRejected() {
        var sender = new ResendEmailSender("fixture", "test@example.test");
        assertThrows(IllegalArgumentException.class, () ->
                sender.renderContent("password_reset", Map.of("link", "javascript:alert(1)")));
    }

    @Test
    void accountEmailChangeRendersOnlySixDigitCodeAndFixedInstructions() {
        var sender = new ResendEmailSender("fixture", "test@example.test");
        String html = sender.renderContent("account_email_change", Map.of(
                "code", "012345", "idempotencyKey", "private-request-key",
                "temporaryPassword", "never-render-password", "token", "never-render-token",
                "link", "javascript:never-render", "unexpected", "never-render-extra"));
        assertTrue(html.contains("Confirma tu nuevo correo"));
        assertTrue(html.contains("012345"));
        assertTrue(html.contains("10 minutos"));
        assertTrue(html.contains("portal o en la app"));
        assertFalse(html.contains("private-request-key"));
        assertFalse(html.contains("never-render"));
        assertFalse(html.contains("href="));
        for (String invalid : new String[]{"12345", "1234567", "<12345", "abcdef"}) {
            assertThrows(IllegalArgumentException.class, () -> sender.renderContent("account_email_change", Map.of("code", invalid)));
        }
        assertThrows(IllegalArgumentException.class, () -> sender.renderContent("account_email_change", Map.of()));
    }

    @Test
    void accountEmailChangedNoticeNeverRendersCredentialsOrCode() {
        var sender = new ResendEmailSender("fixture", "test@example.test");
        String html = sender.renderContent("account_email_changed", Map.of(
                "code", "never-expose-code", "temporaryPassword", "never-expose-password",
                "token", "never-expose-token", "idempotencyKey", "never-expose-key"));
        assertTrue(html.contains("Tu correo fue actualizado"));
        assertTrue(html.contains("Si no solicitaste este cambio"));
        assertFalse(html.contains("never-expose"));
        assertFalse(html.contains("href="));
    }

    @SuppressWarnings("unchecked")
    @Test
    void providerErrorsAreSanitizedAndSuccessfulResponsesRequireAnIdentifier() throws Exception {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> response = mock(HttpResponse.class);
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);
        when(response.statusCode()).thenReturn(403);
        var sender = new ResendEmailSender("fixture-private-key", "test@notifications.fixture.org", client);
        var error = assertThrows(IllegalStateException.class, () ->
                sender.sendEmail("qa@example.test", "Test", "password_changed", Map.of()));
        assertFalse(error.getMessage().contains("fixture-private-key"));

        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("{}");
        assertThrows(IllegalStateException.class, () ->
                sender.sendEmail("qa@example.test", "Test", "password_changed", Map.of()));

        when(response.body()).thenReturn("{\"id\":\"fixture-provider-id\"}");
        assertEquals("fixture-provider-id", sender.sendEmail(
                "qa@example.test", "Test", "password_changed", Map.of("idempotencyKey", "mail-qa-1")));
        var request = org.mockito.ArgumentCaptor.forClass(HttpRequest.class);
        verify(client, times(3)).send(request.capture(), any(HttpResponse.BodyHandler.class));
        assertEquals("mail-qa-1", request.getValue().headers().firstValue("Idempotency-Key").orElseThrow());
    }

    @Test
    void incompleteProductionConfigurationNeverSilentlySimulates() {
        var config = new EmailConfig();
        var sender = config.primaryEmailSender(
                "production",
                "resend",
                "none",
                new ResendEmailSender("", "test@example.test"),
                new SimulationEmailSender(),
                null
        );
        assertThrows(IllegalStateException.class, () ->
                sender.sendEmail("qa@example.test", "Test", "password_changed", Map.of()));
    }
}
