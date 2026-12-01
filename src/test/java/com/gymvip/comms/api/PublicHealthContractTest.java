package com.gymvip.comms.api;

import com.gymvip.comms.infrastructure.MetaWhatsAppSender;
import com.gymvip.comms.infrastructure.EmailConfig.EmailRouting;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class PublicHealthContractTest {
    @Test
    void publicHealthExposesOnlyLivenessWithoutConsultingProviders() {
        var meta = mock(MetaWhatsAppSender.class);
        var email = mock(EmailRouting.class);
        var controller = new HealthController("production", true, "meta", meta, email);

        var response = controller.health();

        assertEquals(200, response.getStatusCode().value());
        assertEquals(Set.of("service", "status", "timestamp"), response.getBody().keySet());
        assertEquals("UP", response.getBody().get("status"));
        verifyNoInteractions(meta, email);
    }
}
