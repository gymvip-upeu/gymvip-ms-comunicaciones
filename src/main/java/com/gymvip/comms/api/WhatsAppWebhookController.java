package com.gymvip.comms.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.comms.domain.CommunicationAttempt;
import com.gymvip.comms.infrastructure.CommunicationAttemptRepository;
import com.gymvip.comms.domain.CommunicationStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Endpoint oficial de Webhook para Meta Cloud API (WhatsApp Business).
 * HU-17 T09.
 */
@RestController
@RequestMapping("/api/v1/webhooks/whatsapp")
public class WhatsAppWebhookController {
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.core.env.Environment environment = new org.springframework.core.env.StandardEnvironment();

    private static final Logger log = LoggerFactory.getLogger(WhatsAppWebhookController.class);

    private final String verifyToken;
    private final String appSecret;
    private final String commsMode;
    private final CommunicationAttemptRepository attemptRepository;
    private final ObjectMapper objectMapper;

    public WhatsAppWebhookController(
            @Value("${whatsapp.webhook-verify-token:gymvip_meta_webhook_token_2026}") String verifyToken,
            @Value("${whatsapp.app-secret:}") String appSecret,
            @Value("${comms.mode:simulation}") String commsMode,
            CommunicationAttemptRepository attemptRepository,
            ObjectMapper objectMapper
    ) {
        this.verifyToken = verifyToken;
        this.appSecret = appSecret;
        this.commsMode = commsMode;
        this.attemptRepository = attemptRepository;
        this.objectMapper = objectMapper;
    }

    /**
     * Verificación del Webhook por el portal de Meta for Developers.
     * Meta envía hub.mode, hub.verify_token y hub.challenge vía GET.
     */
    @GetMapping
    public ResponseEntity<String> verifyWebhook(
            @RequestParam(name = "hub.mode", required = false) String mode,
            @RequestParam(name = "hub.verify_token", required = false) String token,
            @RequestParam(name = "hub.challenge", required = false) String challenge
    ) {
        log.info("[WEBHOOK WHATSAPP] Solicitud de verificación recibida. Mode: {}, Token: {}", mode, token != null ? "***" : "null");

        if (com.gymvip.comms.infrastructure.ProductionPolicy.isProduction(commsMode, environment) &&
                (verifyToken == null || verifyToken.isBlank() || "gymvip_meta_webhook_token_2026".equals(verifyToken.trim()))) {
            log.error("[WEBHOOK WHATSAPP CRITICAL] Token de verificación por defecto rechazado en producción.");
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Default webhook verify token rejected in production");
        }

        if ("subscribe".equals(mode) && verifyToken != null && !verifyToken.isBlank() && token != null
                && MessageDigest.isEqual(verifyToken.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
            log.info("[WEBHOOK WHATSAPP] Verificación exitosa. Retornando challenge a Meta.");
            return ResponseEntity.ok(challenge);
        }

        log.warn("[WEBHOOK WHATSAPP] Token de verificación inválido o ausente.");
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Verification token mismatch");
    }

    /**
     * Recepción de eventos en tiempo real: cambios de estado y mensajes entrantes.
     * Valida firma criptográfica X-Hub-Signature-256 cuando WHATSAPP_APP_SECRET esté configurado.
     */
    @PostMapping
    @Transactional
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> handleWebhookPayload(
            @RequestHeader(name = "X-Hub-Signature-256", required = false) String signatureHeader,
            @RequestBody String rawPayload
    ) {
        log.info("[WEBHOOK WHATSAPP] Notificación de evento entrante recibida de Meta.");

        if (com.gymvip.comms.infrastructure.ProductionPolicy.isProduction(commsMode, environment) && (appSecret == null || appSecret.isBlank())) {
            log.error("[WEBHOOK WHATSAPP CRITICAL] En producción se exige WHATSAPP_APP_SECRET para validar firmas.");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Firma criptográfica HMAC requerida en producción"));
        }

        if (appSecret != null && !appSecret.isBlank()) {
            if (!isValidSignature(rawPayload, signatureHeader)) {
                log.warn("[WEBHOOK WHATSAPP] Firma X-Hub-Signature-256 rechazada.");
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Firma criptográfica inválida"));
            }
        }

        try {
            Map<String, Object> payload = objectMapper.readValue(rawPayload, Map.class);
            List<Map<String, Object>> entryList = (List<Map<String, Object>>) payload.get("entry");
            if (entryList == null || entryList.isEmpty()) {
                return ResponseEntity.ok(Map.of("status", "IGNORED", "reason", "no_entry"));
            }

            for (Map<String, Object> entry : entryList) {
                List<Map<String, Object>> changes = (List<Map<String, Object>>) entry.get("changes");
                if (changes == null) continue;

                for (Map<String, Object> change : changes) {
                    Map<String, Object> value = (Map<String, Object>) change.get("value");
                    if (value == null) continue;

                    // 1. Procesar Actualizaciones de Estado de Envío (HU-17 T05 / T09)
                    List<Map<String, Object>> statuses = (List<Map<String, Object>>) value.get("statuses");
                    if (statuses != null) {
                        for (Map<String, Object> st : statuses) {
                            String wamid = String.valueOf(st.get("id"));
                            String statusStr = String.valueOf(st.get("status")).toLowerCase();

                            Optional<CommunicationAttempt> opt = attemptRepository.findByExternalMessageId(wamid);
                            if (opt.isPresent()) {
                                CommunicationAttempt attempt = opt.get();
                                // While a retry owns this row, an old dispatch cannot release it.
                                // A late confirmed delivery remains authoritative and prevents re-sending.
                                if (attempt.getStatus() == CommunicationStatus.SOLICITADO
                                        && !"delivered".equals(statusStr) && !"read".equals(statusStr)) continue;
                                // Late/out-of-order failures must never erase a confirmed delivery.
                                if ((attempt.getReadAt() != null || attempt.getStatus() == CommunicationStatus.LEIDO)
                                        || ((attempt.getDeliveredAt() != null || attempt.getStatus() == CommunicationStatus.ENTREGADO)
                                            && !"read".equals(statusStr))) continue;
                                switch (statusStr) {
                                    case "sent" -> {
                                        attempt.setStatus(CommunicationStatus.ENVIADO);
                                        if (attempt.getSentAt() == null) attempt.setSentAt(LocalDateTime.now());
                                    }
                                    case "delivered" -> {
                                        attempt.setStatus(CommunicationStatus.ENTREGADO);
                                        attempt.setDeliveredAt(LocalDateTime.now());
                                    }
                                    case "read" -> {
                                        attempt.setStatus(CommunicationStatus.LEIDO);
                                        attempt.setReadAt(LocalDateTime.now());
                                    }
                                    case "failed" -> {
                                        attempt.setStatus(CommunicationStatus.FALLIDO);
                                        List<Map<String, Object>> errors = (List<Map<String, Object>>) st.get("errors");
                                        String err = (errors != null && !errors.isEmpty())
                                                ? String.valueOf(errors.get(0).get("title"))
                                                : "Error de entrega informado por Meta";
                                        attempt.setErrorMessage(err);
                                    }
                                    default -> attempt.setStatus(CommunicationStatus.DESCONOCIDO);
                                }
                                attemptRepository.save(attempt);
                                log.info("[WEBHOOK WHATSAPP] Estado de {} actualizado a {}", wamid, attempt.getStatus());
                            }
                        }
                    }

                    // 2. Procesar Respuestas Entrantes de Clientes (HU-17 T09, soporte BSUID y Username Meta 2026)
                    List<Map<String, Object>> contacts = (List<Map<String, Object>>) value.get("contacts");
                    String contactProfileName = null;
                    String contactUsername = null;
                    if (contacts != null && !contacts.isEmpty()) {
                        Map<String, Object> firstContact = contacts.get(0);
                        if (firstContact.get("profile") instanceof Map<?, ?> prof) {
                            contactProfileName = String.valueOf(prof.get("name"));
                        }
                        if (firstContact.get("username") != null) {
                            contactUsername = String.valueOf(firstContact.get("username"));
                        }
                    }

                    List<Map<String, Object>> messages = (List<Map<String, Object>>) value.get("messages");
                    if (messages != null) {
                        for (Map<String, Object> msg : messages) {
                            String from = String.valueOf(msg.get("from"));
                            String msgId = String.valueOf(msg.get("id"));
                            Map<String, Object> textObj = (Map<String, Object>) msg.get("text");
                            String textBody = textObj != null ? String.valueOf(textObj.get("body")) : "[Mensaje no texto]";

                            String maskedSender = CommunicationAttempt.maskRecipient(from);
                            String maskedUsername = contactUsername != null ? CommunicationAttempt.maskRecipient(contactUsername, com.gymvip.comms.domain.RecipientType.USERNAME) : "N/A";

                            log.info("[WEBHOOK WHATSAPP] Notificación de mensaje entrante de {} (Perfil: {}, Username: {}): ID={}, Contenido: [RESERVADO_POR_PRIVACIDAD]",
                                    maskedSender, contactProfileName != null ? contactProfileName : "N/A", maskedUsername, msgId);
                        }
                    }
                }
            }

            return ResponseEntity.ok(Map.of("status", "PROCESSED"));

        } catch (Exception e) {
            log.error("[WEBHOOK WHATSAPP] Error al procesar carga de webhook: {}", e.getMessage(), e);
            // Meta exige 200 OK para no reintentar indefinidamente eventos con sintaxis imprevista
            return ResponseEntity.ok(Map.of("status", "ERROR_HANDLED", "error", e.getMessage()));
        }
    }

    private boolean isValidSignature(String rawBody, String signatureHeader) {
        if (signatureHeader == null || !signatureHeader.startsWith("sha256=")) {
            return false;
        }
        try {
            String expectedHash = signatureHeader.substring("sha256=".length()).trim();
            Mac mac = Mac.getInstance("HmacSHA256");
            SecretKeySpec secretKey = new SecretKeySpec(appSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
            mac.init(secretKey);
            byte[] bytes = mac.doFinal(rawBody.getBytes(StandardCharsets.UTF_8));
            StringBuilder hexString = new StringBuilder();
            for (byte b : bytes) {
                String hex = Integer.toHexString(0xff & b);
                if (hex.length() == 1) hexString.append('0');
                hexString.append(hex);
            }
            return MessageDigest.isEqual(hexString.toString().getBytes(StandardCharsets.UTF_8), expectedHash.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            log.error("[WEBHOOK WHATSAPP] Error al verificar firma HMAC-SHA256: {}", e.getMessage());
            return false;
        }
    }
}
