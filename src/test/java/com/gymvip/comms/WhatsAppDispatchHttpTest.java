package com.gymvip.comms;

import com.fasterxml.jackson.databind.JsonNode;
import com.gymvip.comms.domain.CommunicationStatus;
import com.gymvip.comms.domain.WhatsAppSender;
import com.gymvip.comms.domain.WhatsAppTemplate;
import com.gymvip.comms.infrastructure.CommunicationAttemptRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "comms.service-token=local-comms-fixture-key"})
class WhatsAppDispatchHttpTest {
    private static final String PATH = "/api/v1/messages/whatsapp";

    @Autowired private TestRestTemplate http;
    @Autowired private CommunicationAttemptRepository attempts;
    @MockitoBean private WhatsAppSender provider;

    @Test void confirmsOneDispatchAndKeepsReceiptBoundToIntendedMember() throws Exception {
        String requestId = "fixture-" + UUID.randomUUID();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(provider.send(any())).thenAnswer(invocation -> {
            entered.countDown();
            if (!release.await(20, TimeUnit.SECONDS)) throw new IllegalStateException("fixture timeout");
            return WhatsAppSender.SendResult.success("wamid.fixture-receipt", CommunicationStatus.ACEPTADO_PROVEEDOR);
        });

        var request = Map.<String, Object>of(
                "requestId", requestId,
                "phoneNumber", "+12025550112",
                "templateName", WhatsAppTemplate.TEMPLATE_EXPIRY_REMINDER,
                "parameters", List.of("Socio sintético", "Plan de prueba", "2026-12-31", "7"),
                "consentWhatsapp", true,
                "clientId", UUID.randomUUID(),
                "membershipId", UUID.randomUUID());

        assertThat(http.postForEntity(PATH, request, JsonNode.class).getStatusCode().value()).isEqualTo(401);
        var original = CompletableFuture.supplyAsync(() ->
                http.postForEntity(PATH, authorized(request), JsonNode.class));
        try {
            assertThat(entered.await(20, TimeUnit.SECONDS)).isTrue();

            var pending = http.postForEntity(PATH, authorized(request), JsonNode.class);
            assertThat(pending.getStatusCode().value()).isEqualTo(200);
            assertThat(pending.getBody().path("status").asText()).isEqualTo("SOLICITADO");
            String id = pending.getBody().path("id").asText();

            var unrelatedMember = new HashMap<>(request);
            unrelatedMember.put("clientId", UUID.randomUUID());
            var conflicting = http.postForEntity(PATH, authorized(unrelatedMember), JsonNode.class);
            assertThat(conflicting.getStatusCode().value()).isEqualTo(400);
            assertThat(conflicting.getBody().has("id")).isFalse();

            release.countDown();
            var accepted = original.get(Duration.ofSeconds(20).toMillis(), TimeUnit.MILLISECONDS);
            assertThat(accepted.getStatusCode().value()).isEqualTo(200);
            assertThat(accepted.getBody().path("id").asText()).isEqualTo(id);
            assertThat(accepted.getBody().path("status").asText()).isEqualTo("ACEPTADO_PROVEEDOR");

            var read = http.exchange("/api/v1/communications/" + id, HttpMethod.GET,
                    authorized(null), JsonNode.class);
            assertThat(read.getStatusCode().value()).isEqualTo(200);
            assertThat(read.getBody().path("externalMessageId").asText()).isEqualTo("wamid.fixture-receipt");
            assertThat(attempts.findByRequestId(requestId)).hasValueSatisfying(attempt ->
                    assertThat(attempt.getAttemptCount()).isEqualTo(1));
            verify(provider).send(any());
        } finally {
            release.countDown();
        }
    }

    private HttpEntity<Map<String, Object>> authorized(Map<String, Object> payload) {
        var headers = new HttpHeaders();
        headers.set("X-Service-Key", "local-comms-fixture-key");
        return new HttpEntity<>(payload, headers);
    }
}
