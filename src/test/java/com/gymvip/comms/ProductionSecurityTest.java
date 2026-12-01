package com.gymvip.comms;

import com.gymvip.comms.infrastructure.*;
import com.gymvip.comms.infrastructure.security.ServiceKeyAuthFilter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProductionSecurityTest {
    @ParameterizedTest @ValueSource(strings = {"prod", "production", "dev,prod", "staging,production"})
    void rejectsKnownFallbackForAllProductionModes(String mode) throws Exception {
        ServiceKeyAuthFilter filter = new ServiceKeyAuthFilter("gymvip-internal-token-2026", mode);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/messages/email");
        request.addHeader("X-Service-Key", "gymvip-internal-token-2026");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (r, s) -> fail("fallback authorized in production"));
        assertEquals(500, response.getStatus());
    }

    @Test void productionProfileOverridesSimulationMode() throws Exception {
        ServiceKeyAuthFilter filter = new ServiceKeyAuthFilter("gymvip-internal-token-2026", "simulation");
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("monitoring", "prod");
        ReflectionTestUtils.setField(filter, "environment", environment);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/messages/email");
        request.addHeader("X-Service-Key", "gymvip-internal-token-2026");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (r, s) -> fail("production profile ignored"));
        assertEquals(500, response.getStatus());
    }

    @Test void blankTokenNeverAuthenticatesEvenInDevelopment() throws Exception {
        ServiceKeyAuthFilter filter = new ServiceKeyAuthFilter("", "simulation");
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/messages/email");
        request.addHeader("X-Service-Key", "");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (r, s) -> fail("blank token authenticated"));
        assertEquals(401, response.getStatus());
    }

    @Test void defaultProductionProfileClosesFallbackWhenNoProfileIsActive() throws Exception {
        var filter = new ServiceKeyAuthFilter("gymvip-internal-token-2026", "simulation");
        var environment = new MockEnvironment();
        environment.setDefaultProfiles("production");
        ReflectionTestUtils.setField(filter, "environment", environment);
        var request = new MockHttpServletRequest("POST", "/api/v1/messages/email");
        request.addHeader("X-Service-Key", "gymvip-internal-token-2026");
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (r, s) -> fail("default production profile ignored"));
        assertEquals(500, response.getStatus());
    }

    @Test void explicitDevelopmentProfileOverridesInactiveProductionDefault() {
        var environment = new MockEnvironment();
        environment.setDefaultProfiles("production");
        environment.setActiveProfiles("development");
        assertFalse(ProductionPolicy.isProduction("simulation", environment));
    }

    @Test void knownFallbackCannotBeDisguisedWithWhitespace() throws Exception {
        var filter = new ServiceKeyAuthFilter(" gymvip-internal-token-2026 ", "production");
        var request = new MockHttpServletRequest("POST", "/api/v1/messages/email");
        request.addHeader("X-Service-Key", " gymvip-internal-token-2026 ");
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (r, s) -> fail("padded fallback authenticated"));
        assertEquals(500, response.getStatus());
        var webhook = new com.gymvip.comms.api.WhatsAppWebhookController(
                " gymvip_meta_webhook_token_2026 ", "", "prod", null, new com.fasterxml.jackson.databind.ObjectMapper());
        assertEquals(403, webhook.verifyWebhook("subscribe", " gymvip_meta_webhook_token_2026 ", "fixture").getStatusCode().value());
    }

    @Test void productionNeverSelectsSimulationAdapters() {
        var whatsAppConfig = new WhatsAppConfig();
        var simulationWhatsApp = mock(SimulationWhatsAppSender.class);
        var whatsapp = whatsAppConfig.primaryWhatsAppSender("prod", true, "simulation",
                mock(MetaWhatsAppSender.class), simulationWhatsApp);
        assertFalse(whatsapp.send(new com.gymvip.comms.domain.WhatsAppSender.WhatsAppSendRequest(
                "+51987654321", "notice", "es", java.util.List.of())).success());
        verifyNoInteractions(simulationWhatsApp);
        var emailConfig = new EmailConfig();
        var simulationEmail = mock(SimulationEmailSender.class);
        var email = emailConfig.primaryEmailSender("prod", "simulation", "none", mock(ResendEmailSender.class), simulationEmail, null);
        assertThrows(IllegalStateException.class, () -> email.sendEmail("ana@example.test", "Notice", "notice", java.util.Map.of()));
        verifyNoInteractions(simulationEmail);
    }
}
