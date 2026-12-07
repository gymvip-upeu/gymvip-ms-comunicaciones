package com.gymvip.comms;

import com.gymvip.comms.domain.*;
import com.gymvip.comms.infrastructure.CommunicationAttemptRepository;
import com.gymvip.comms.infrastructure.JpaCommunicationAttemptStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class CommunicationRetryTest {
    @Autowired CommunicationAttemptRepository repository;
    @Autowired RetryPayloadCodec payloadCodec;

    private WhatsAppService newService(WhatsAppSender sender,CommunicationAttemptRepository repository) {
        return newService(sender,repository,null);
    }
    private WhatsAppService newService(WhatsAppSender sender,CommunicationAttemptRepository repository,EmailSender emailSender) {
        return new WhatsAppService(sender,new JpaCommunicationAttemptStore(repository),emailSender,payloadCodec);
    }
    @Autowired com.gymvip.comms.api.WhatsAppWebhookController webhook;
    @org.springframework.beans.factory.annotation.Value("${whatsapp.app-secret}") String webhookSecret;

    private WhatsAppService.SendWhatsAppNotificationRequest request() {
        return new WhatsAppService.SendWhatsAppNotificationRequest("retry-" + UUID.randomUUID(), "987654321",
                WhatsAppTemplate.TEMPLATE_EXPIRY_REMINDER, "en_US", List.of("Ana", "VIP", "2026-12-01", "7"),
                true, null, "Ana", null);
    }

    @Test void retriesOriginalWhatsAppLanguageAndParameters() {
        AtomicReference<WhatsAppSender.WhatsAppSendRequest> retried = new AtomicReference<>();
        AtomicInteger sends = new AtomicInteger();
        WhatsAppService service = newService(r -> {
            retried.set(r);
            return sends.incrementAndGet() == 1 ? WhatsAppSender.SendResult.failure("unavailable", true)
                    : WhatsAppSender.SendResult.success("accepted", CommunicationStatus.ACEPTADO_PROVEEDOR);
        }, repository);
        var original = request();
        var first = service.processSendRequest(original);
        var result = service.retryAttempt(first.id());
        assertEquals("en_US", retried.get().language());
        assertEquals(original.parameters(), retried.get().parameters());
        assertEquals(original.templateName(), retried.get().templateName());
        assertEquals(CommunicationStatus.ACEPTADO_PROVEEDOR, result.status());
        assertNull(result.sentAt(), "provider acceptance is not sent confirmation");
        assertEquals(2, result.attemptCount());
    }

    @Test void legacyEmailWithoutPayloadNeverGoesToWhatsApp() {
        AtomicInteger sends = new AtomicInteger();
        WhatsAppService service = newService(r -> {
            sends.incrementAndGet();
            return WhatsAppSender.SendResult.success("wrong-channel", CommunicationStatus.ENVIADO);
        }, repository);
        CommunicationAttempt legacy = new CommunicationAttempt(UUID.randomUUID(), "legacy-" + UUID.randomUUID(),
                ChannelType.EMAIL, "ana@example.test", null, "Ana", null, "notice", "legacy summary");
        legacy.setStatus(CommunicationStatus.FALLIDO);
        repository.saveAndFlush(legacy);
        assertThrows(IllegalStateException.class, () -> service.retryAttempt(legacy.getId()));
        assertEquals(0, sends.get());
        assertEquals(1, repository.findById(legacy.getId()).orElseThrow().getAttemptCount());
    }

    @Test void persistedLegacyEmailJsonStillRoutesToEmailWithItsOriginalContent() {
        var legacy=new CommunicationAttempt(UUID.randomUUID(),"legacy-json-"+UUID.randomUUID(),
                ChannelType.EMAIL,"synthetic@example.test",null,"Synthetic",null,"notice","Legacy fixture");
        legacy.setStatus(CommunicationStatus.FALLIDO);
        legacy.setRetryPayload("""
                {"channel":"EMAIL","templateName":"notice","language":null,"parameters":null,
                 "subject":"Original subject","variables":{"name":"Synthetic"}}
                """);
        repository.saveAndFlush(legacy);
        var service=newService(request->fail("Email snapshot routed to WhatsApp"),repository,
                (to,subject,template,variables)->{
                    assertEquals("synthetic@example.test",to);assertEquals("Original subject",subject);
                    assertEquals("notice",template);assertEquals(Map.of("name","Synthetic"),variables);
                    return "legacy-provider-receipt";
                });
        var result=service.retryAttempt(legacy.getId());
        assertEquals("EMAIL",result.channel());assertEquals(2,result.attemptCount());
        assertEquals(CommunicationStatus.ACEPTADO_PROVEEDOR,result.status());assertNull(result.sentAt());
    }

    @Test void retriesEmailWithOriginalSubjectTemplateAndVariables() {
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<Map<String, Object>> received = new AtomicReference<>();
        EmailSender sender = (to, subject, template, variables) -> {
            assertEquals("ana@example.test", to);
            assertEquals("Renewal", subject);
            assertEquals("notice", template);
            received.set(variables);
            if (calls.incrementAndGet() == 1) throw new EmailDispatchRejectedException("rejected");
            return "mail-accepted";
        };
        WhatsAppService service = newService(r -> fail("email must not use WhatsApp"), repository, sender);
        var first = service.processEmailRequest("ana@example.test", "Renewal", "notice", Map.of("name", "Ana"));
        var response = service.retryAttempt(first.id());
        assertEquals("EMAIL", response.channel());
        assertEquals(Map.of("name", "Ana"), received.get());
        assertEquals(CommunicationStatus.ACEPTADO_PROVEEDOR, response.status());
        assertNull(response.sentAt());
    }

    @Test void onlyOneConcurrentRetryDispatches() throws Exception {
        CountDownLatch inProvider = new CountDownLatch(1);
        CountDownLatch releaseProvider = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        WhatsAppService service = newService(r -> {
            if (calls.incrementAndGet() == 1) return WhatsAppSender.SendResult.failure("rejected", true);
            inProvider.countDown();
            try { assertTrue(releaseProvider.await(10, TimeUnit.SECONDS)); }
            catch (InterruptedException e) { throw new IllegalStateException(e); }
            return WhatsAppSender.SendResult.success("accepted", CommunicationStatus.ACEPTADO_PROVEEDOR);
        }, repository);
        UUID id = service.processSendRequest(request()).id();
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<?> first = executor.submit(() -> service.retryAttempt(id));
            try {
                assertTrue(inProvider.await(10, TimeUnit.SECONDS));
                assertThrows(IllegalStateException.class, () -> service.retryAttempt(id));
            } finally { releaseProvider.countDown(); }
            first.get(10, TimeUnit.SECONDS);
        }
        assertEquals(2, calls.get());
        assertEquals(2, repository.findById(id).orElseThrow().getAttemptCount());
    }

    @Test void confirmedDeliveryCannotBeRetriedEvenAfterFailureEvent() {
        AtomicInteger calls = new AtomicInteger();
        WhatsAppService service = newService(r -> {
            calls.incrementAndGet(); return WhatsAppSender.SendResult.failure("rejected", true);
        }, repository);
        UUID id = service.processSendRequest(request()).id();
        CommunicationAttempt delivered = repository.findById(id).orElseThrow();
        delivered.setDeliveredAt(java.time.LocalDateTime.now());
        delivered.setStatus(CommunicationStatus.FALLIDO);
        repository.saveAndFlush(delivered);
        assertThrows(IllegalStateException.class, () -> service.retryAttempt(id));
        assertEquals(1, calls.get());
    }

    @Test void unknownProviderOutcomeCannotBeRetriedAgain() {
        AtomicInteger calls = new AtomicInteger();
        WhatsAppService service = newService(r -> {
            if (calls.incrementAndGet() == 1) return WhatsAppSender.SendResult.failure("rejected", true);
            throw new IllegalStateException("transport outcome unknown");
        }, repository);
        UUID id = service.processSendRequest(request()).id();
        assertEquals(CommunicationStatus.DESCONOCIDO, service.retryAttempt(id).status());
        assertThrows(IllegalStateException.class, () -> service.retryAttempt(id));
        assertEquals(2, calls.get());
    }

    @Test void securityEmailAndSensitiveVariablesAreNotPersistedForReplay() {
        var service = newService(r -> fail("wrong channel"), repository,
                (to, subject, template, variables) -> { throw new EmailDispatchRejectedException("rejected"); });
        var code = service.processEmailRequest("ana@example.test", "Code", "member_signup_code", Map.of("code", "fixture-code"));
        var password = service.processEmailRequest("ana@example.test", "Notice", "notice", Map.of("temporaryPassword", "fixture-password"));
        var emailChange = service.processEmailRequest("ana@example.test", "Confirm email", "account_email_change", Map.of("code", "012345"));
        var emailChanged = service.processEmailRequest("ana@example.test", "Email changed", "account_email_changed", Map.of("notice", "updated"));
        assertNull(repository.findById(code.id()).orElseThrow().getRetryPayload());
        assertNull(repository.findById(password.id()).orElseThrow().getRetryPayload());
        assertNull(repository.findById(emailChange.id()).orElseThrow().getRetryPayload());
        assertNull(repository.findById(emailChanged.id()).orElseThrow().getRetryPayload());
        assertThrows(IllegalStateException.class, () -> service.retryAttempt(code.id()));
        assertThrows(IllegalStateException.class, () -> service.retryAttempt(emailChange.id()));
        assertThrows(IllegalStateException.class, () -> service.retryAttempt(emailChanged.id()));
    }

    @Test void repeatedEmailChangeDispatchUsesTheSameReceiptWithoutSendingAgain() {
        var calls = new AtomicInteger();
        var service = newService(r -> fail("wrong channel"), repository,
                (to, subject, template, variables) -> "provider-" + calls.incrementAndGet());
        var variables = Map.<String,Object>of("code", "012345", "idempotencyKey", UUID.randomUUID().toString());
        var first = service.processEmailRequest("qa@example.test", "Confirm email", "account_email_change", variables);
        var replay = service.processEmailRequest("qa@example.test", "Confirm email", "account_email_change", variables);
        assertEquals(first.id(), replay.id());
        assertEquals(1, calls.get());
        assertThrows(IllegalArgumentException.class, () -> service.processEmailRequest(
                "another@example.test", "Confirm email", "account_email_change", variables));
        assertEquals(1, calls.get());
    }

    @Test void concurrentEmailChangeCannotUseAnotherTransportWhileDispatchIsPending() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var service = newService(r -> fail("wrong channel"), repository,
                (to, subject, template, variables) -> {
                    calls.incrementAndGet();
                    entered.countDown();
                    try {
                        assertTrue(release.await(10, TimeUnit.SECONDS));
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("Test interrupted.");
                    }
                    return "provider-receipt";
                });
        var variables = Map.<String,Object>of("code", "012345", "idempotencyKey", UUID.randomUUID().toString());
        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var submission = executor.submit(() ->
                    service.processEmailRequest("qa@example.test", "Confirm email", "account_email_change", variables));
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                var pending = service.processEmailRequest("qa@example.test", "Confirm email", "account_email_change", variables);
                assertEquals(CommunicationStatus.SOLICITADO, pending.status());
                assertNull(pending.externalMessageId());
                release.countDown();
                var accepted = submission.get(10, TimeUnit.SECONDS);
                assertEquals(pending.id(), accepted.id());
                assertEquals(CommunicationStatus.ACEPTADO_PROVEEDOR, accepted.status());
                assertEquals(1, calls.get());
            } finally {
                release.countDown();
            }
        }
    }

    @Test void oversizedReplayPayloadIsRejectedBeforeDispatch() {
        var service = newService(r -> fail("oversized content dispatched"), repository,
                (to, subject, template, variables) -> fail("oversized content dispatched"));
        assertThrows(IllegalArgumentException.class, () -> service.processEmailRequest("ana@example.test", "Notice", "notice",
                Map.of("name", "a".repeat(17_000))));
    }

    @Test void finalizationCannotOverwriteDeliveryConfirmedWhileRetryIsInFlight() {
        AtomicReference<UUID> id = new AtomicReference<>();
        AtomicInteger calls = new AtomicInteger();
        var service = newService(r -> {
            if (calls.incrementAndGet() == 1) return WhatsAppSender.SendResult.failure("rejected", true);
            var delivered = repository.findById(id.get()).orElseThrow();
            delivered.setStatus(CommunicationStatus.ENTREGADO);
            delivered.setDeliveredAt(java.time.LocalDateTime.now());
            repository.saveAndFlush(delivered);
            return WhatsAppSender.SendResult.success("new-acceptance", CommunicationStatus.ACEPTADO_PROVEEDOR);
        }, repository);
        id.set(service.processSendRequest(request()).id());
        assertEquals(CommunicationStatus.ENTREGADO, service.retryAttempt(id.get()).status());
    }

    @Test void attemptBudgetSurvivesSequentialRetriesAndStopsAtThree() {
        AtomicInteger calls = new AtomicInteger();
        var service = newService(r -> {
            calls.incrementAndGet(); return WhatsAppSender.SendResult.failure("rejected", true);
        }, repository);
        UUID id = service.processSendRequest(request()).id();
        assertEquals(2, service.retryAttempt(id).attemptCount());
        assertEquals(3, service.retryAttempt(id).attemptCount());
        assertThrows(IllegalStateException.class, () -> service.retryAttempt(id));
        assertEquals(3, calls.get());
    }

    @Test void whatsAppCredentialMarkersAndOtpAreNeverPersistedForReplay() {
        var service = newService(r -> WhatsAppSender.SendResult.failure("rejected", true), repository);
        for (String sensitive : List.of("temporaryPassword=fixture-password", "123456", "codigo de verificacion: fixture")) {
            var request = new WhatsAppService.SendWhatsAppNotificationRequest("sensitive-" + UUID.randomUUID(),
                    "987654321", WhatsAppTemplate.TEMPLATE_EXPIRY_REMINDER, "es",
                    List.of("Ana", "VIP", "2026-12-01", sensitive), true, null, "Ana", null);
            var receipt = service.processSendRequest(request);
            var stored = repository.findById(receipt.id()).orElseThrow();
            assertNull(stored.getRetryPayload());
            assertFalse(stored.getPayloadSummary().contains(sensitive));
            assertThrows(IllegalStateException.class, () -> service.retryAttempt(receipt.id()));
        }
    }

    @Test void authenticationTemplatesCannotEnterWhatsAppReplayWorkflow() {
        var service = newService(r -> fail("authentication entered utility channel"), repository);
        var request = new WhatsAppService.SendWhatsAppNotificationRequest("otp-" + UUID.randomUUID(),
                "987654321", "member_signup_code", "es", List.of("123456"), true, null, "Ana", null);
        assertThrows(IllegalArgumentException.class, () -> service.processSendRequest(request));
        assertTrue(repository.findByRequestId(request.requestId()).isEmpty());
    }

    @Test void lateFailureWebhookForPreviousDispatchCannotReleaseAnActiveRetry() throws Exception {
        var inProvider = new CountDownLatch(1);
        var releaseProvider = new CountDownLatch(1);
        var calls = new AtomicInteger();
        String previousId = "old-" + UUID.randomUUID();
        var service = newService(r -> {
            int call = calls.incrementAndGet();
            if (call == 1) return new WhatsAppSender.SendResult(false, previousId, CommunicationStatus.FALLIDO, "rejected", true);
            if (call == 2) {
                inProvider.countDown();
                try { assertTrue(releaseProvider.await(10, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new IllegalStateException(e); }
            }
            return WhatsAppSender.SendResult.success("new-acceptance", CommunicationStatus.ACEPTADO_PROVEEDOR);
        }, repository);
        UUID id = service.processSendRequest(request()).id();
        try (var executor = Executors.newSingleThreadExecutor()) {
            Future<?> first = executor.submit(() -> service.retryAttempt(id));
            try {
                assertTrue(inProvider.await(10, TimeUnit.SECONDS));
                String payload = "{\"entry\":[{\"changes\":[{\"value\":{\"statuses\":[{\"id\":\"" + previousId + "\",\"status\":\"failed\"}]}}]}]}";
                var mac = javax.crypto.Mac.getInstance("HmacSHA256");
                mac.init(new javax.crypto.spec.SecretKeySpec(webhookSecret.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
                String signature = "sha256=" + java.util.HexFormat.of().formatHex(mac.doFinal(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                assertEquals(200, webhook.handleWebhookPayload(signature, payload).getStatusCode().value());
                assertEquals(CommunicationStatus.SOLICITADO, repository.findById(id).orElseThrow().getStatus());
                assertThrows(IllegalStateException.class, () -> service.retryAttempt(id));
            } finally { releaseProvider.countDown(); }
            first.get(10, TimeUnit.SECONDS);
        }
        assertEquals(2, calls.get());
        assertEquals(CommunicationStatus.ACEPTADO_PROVEEDOR, repository.findById(id).orElseThrow().getStatus());
    }
}
