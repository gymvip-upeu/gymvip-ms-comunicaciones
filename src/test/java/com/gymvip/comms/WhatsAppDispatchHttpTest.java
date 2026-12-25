package com.gymvip.comms;

import com.fasterxml.jackson.databind.JsonNode;
import com.gymvip.comms.domain.CommunicationStatus;
import com.gymvip.comms.domain.WhatsAppSender;
import com.gymvip.comms.domain.WhatsAppTemplate;
import com.gymvip.comms.infrastructure.CommunicationAttemptRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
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
import static org.mockito.Mockito.times;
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

        var request = notification(requestId);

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

    @Test void authorizedRetryKeepsOriginalRecipientAndPersistsAcceptance() {
        String requestId = "fixture-retry-" + UUID.randomUUID();
        when(provider.send(any()))
                .thenReturn(WhatsAppSender.SendResult.failure("Rechazo temporal sintético", true))
                .thenReturn(WhatsAppSender.SendResult.success("wamid.fixture-retried", CommunicationStatus.ACEPTADO_PROVEEDOR));

        var first = http.postForEntity(PATH, authorized(notification(requestId)), JsonNode.class);
        assertThat(first.getStatusCode().value()).isEqualTo(200);
        assertThat(first.getBody().path("status").asText()).isEqualTo("FALLIDO");
        String retryPath = "/api/v1/communications/" + first.getBody().path("id").asText() + "/retry";
        assertThat(http.postForEntity(retryPath, null, JsonNode.class).getStatusCode().value()).isEqualTo(401);

        var recovered = http.postForEntity(retryPath, authorized(null), JsonNode.class);
        assertThat(recovered.getStatusCode().value()).isEqualTo(200);
        assertThat(recovered.getBody().path("status").asText()).isEqualTo("ACEPTADO_PROVEEDOR");
        assertThat(recovered.getBody().path("externalMessageId").asText()).isEqualTo("wamid.fixture-retried");
        assertThat(attempts.findByRequestId(requestId)).hasValueSatisfying(attempt ->
                assertThat(attempt.getAttemptCount()).isEqualTo(2));

        assertThat(http.postForEntity(retryPath, authorized(null), JsonNode.class).getStatusCode().value()).isEqualTo(400);
        var requests = ArgumentCaptor.forClass(WhatsAppSender.WhatsAppSendRequest.class);
        verify(provider, times(2)).send(requests.capture());
        var original = requests.getAllValues().getFirst();
        var retried = requests.getAllValues().getLast();
        assertThat(retried.recipientAddress()).isEqualTo(original.recipientAddress());
        assertThat(retried.templateName()).isEqualTo(original.templateName());
        assertThat(retried.parameters()).isEqualTo(original.parameters());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void definitiveProviderRejectionCannotBeRetried(boolean precededByTemporaryFailure) {
        String requestId = "fixture-final-" + UUID.randomUUID();
        var definitive = WhatsAppSender.SendResult.failure("Rechazo definitivo sintético", false);
        if (precededByTemporaryFailure) {
            when(provider.send(any()))
                    .thenReturn(WhatsAppSender.SendResult.failure("Rechazo temporal sintético", true))
                    .thenReturn(definitive);
        } else {
            when(provider.send(any())).thenReturn(definitive);
        }

        var first = http.postForEntity(PATH, authorized(notification(requestId)), JsonNode.class);
        assertThat(first.getStatusCode().value()).isEqualTo(200);
        assertThat(first.getBody().path("status").asText()).isEqualTo("FALLIDO");
        String retryPath = "/api/v1/communications/" + first.getBody().path("id").asText() + "/retry";
        if (precededByTemporaryFailure) {
            var finalRejection = http.postForEntity(retryPath, authorized(null), JsonNode.class);
            assertThat(finalRejection.getStatusCode().value()).isEqualTo(200);
            assertThat(finalRejection.getBody().path("status").asText()).isEqualTo("FALLIDO");
        }

        assertThat(http.postForEntity(retryPath, authorized(null), JsonNode.class).getStatusCode().value()).isEqualTo(400);
        int expectedAttempts = precededByTemporaryFailure ? 2 : 1;
        assertThat(attempts.findByRequestId(requestId)).hasValueSatisfying(attempt -> {
            assertThat(attempt.getRetryPayload()).isNull();
            assertThat(attempt.getAttemptCount()).isEqualTo(expectedAttempts);
        });
        verify(provider, times(expectedAttempts)).send(any());
    }

    private Map<String, Object> notification(String requestId) {
        return Map.<String, Object>of(
                "requestId", requestId,
                "phoneNumber", "+12025550112",
                "templateName", WhatsAppTemplate.TEMPLATE_EXPIRY_REMINDER,
                "parameters", List.of("Socio sintético", "Plan de prueba", "2026-12-31", "7"),
                "consentWhatsapp", true,
                "clientId", UUID.randomUUID(),
                "membershipId", UUID.randomUUID());
    }

    private HttpEntity<Map<String, Object>> authorized(Map<String, Object> payload) {
        var headers = new HttpHeaders();
        headers.set("X-Service-Key", "local-comms-fixture-key");
        return new HttpEntity<>(payload, headers);
    }
}
