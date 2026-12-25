package com.gymvip.comms.domain;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Servicio de negocio para el procesamiento, validación y trazabilidad de WhatsApp.
 * HU-17 T05, T06, T07, T08.
 * Compatible con direccionamiento E.164, BSUID y Usernames (Meta WhatsApp 2026).
 */
@Service
public class WhatsAppService {

    private static final Logger log = LoggerFactory.getLogger(WhatsAppService.class);
    private static final Pattern PHONE_DIGITS_PATTERN = Pattern.compile("^\\+?[0-9]{8,15}$");
    private static final Pattern USERNAME_PATTERN = Pattern.compile("^@?[a-zA-Z0-9._]{3,30}$");
    private static final Pattern BSUID_PATTERN = Pattern.compile("^[a-zA-Z0-9._-]{6,128}$");
    private static final Pattern SENSITIVE_CONTENT = Pattern.compile(
            "password|passwd|contrase[nñ]a|secret|token|credential|authorization|\\botp\\b|verification[ _-]*code|c[oó]digo[ _-]*(?:de[ _-]*)?(?:verificaci[oó]n|autenticaci[oó]n)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern POSSIBLE_OTP = Pattern.compile("\\b[0-9]{6,8}\\b");
    private static final Set<String> SECURITY_TEMPLATES = Set.of("account_activation", "company_activation",
            "company_temporary_password", "member_signup_code", "member_signup_password", "password_reset", "password_changed",
            "account_email_change", "account_email_changed");

    private final WhatsAppSender whatsAppSender;
    private final CommunicationAttemptStore attemptRepository;
    private final EmailSender emailSender;
    private final RetryPayloadCodec payloadCodec;

    @Autowired
    public WhatsAppService(WhatsAppSender whatsAppSender, CommunicationAttemptStore attemptRepository,
                           EmailSender emailSender,RetryPayloadCodec payloadCodec) {
        this.whatsAppSender = whatsAppSender;
        this.attemptRepository = attemptRepository;
        this.emailSender = emailSender;
        this.payloadCodec = payloadCodec;
    }

    private String serializePayload(RetryPayload payload) {
        try {
            String json = payloadCodec.encode(payload);
            if (json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 16_384) {
                throw new IllegalArgumentException("Contenido reintentable excede el límite de 16 KiB");
            }
            return json;
        }
        catch (IllegalArgumentException e) { throw e; }
        catch (Exception e) { throw new IllegalArgumentException("Contenido de comunicación no serializable"); }
    }

    private boolean containsSensitiveVariables(Object value) {
        if (value instanceof Map<?, ?> map) {
            return map.entrySet().stream().anyMatch(entry ->
                    String.valueOf(entry.getKey()).toLowerCase(Locale.ROOT).matches(".*(password|passwd|secret|token|code|credential|authorization|link).*")
                    || containsSensitiveVariables(entry.getValue()));
        }
        if (value instanceof Iterable<?> values) {
            for (Object item : values) if (containsSensitiveVariables(item)) return true;
        }
        if (value instanceof String text) {
            return SENSITIVE_CONTENT.matcher(text).find() || POSSIBLE_OTP.matcher(text).find();
        }
        return false;
    }

    private boolean isSecurityTemplate(String template) {
        String name = template != null ? template.toLowerCase(Locale.ROOT) : "";
        return SECURITY_TEMPLATES.contains(name) || SENSITIVE_CONTENT.matcher(name).find()
                || name.matches(".*(?:signup|authentication|verification|activation).*code.*");
    }

    public record SendWhatsAppNotificationRequest(
            String requestId,
            String phoneNumber,
            String templateName,
            String language,
            List<String> parameters,
            boolean consentWhatsapp,
            UUID clientId,
            String clientName,
            UUID membershipId,
            RecipientType recipientType,
            String recipientAddress
    ) {
        public SendWhatsAppNotificationRequest(
                String requestId,
                String phoneNumber,
                String templateName,
                String language,
                List<String> parameters,
                boolean consentWhatsapp,
                UUID clientId,
                String clientName,
                UUID membershipId
        ) {
            this(requestId, phoneNumber, templateName, language, parameters, consentWhatsapp, clientId, clientName, membershipId,
                    RecipientType.inferFromAddress(phoneNumber), phoneNumber);
        }
    }

    public record CommunicationResponse(
            UUID id,
            String requestId,
            String channel,
            String recipientMasked,
            String clientName,
            String templateName,
            CommunicationStatus status,
            String externalMessageId,
            String errorMessage,
            int attemptCount,
            LocalDateTime createdAt,
            LocalDateTime sentAt
    ) {
        public static CommunicationResponse from(CommunicationAttempt a) {
            return new CommunicationResponse(
                    a.getId(),
                    a.getRequestId(),
                    a.getChannel().name(),
                    a.getRecipientMasked(),
                    a.getClientName(),
                    a.getTemplateName(),
                    a.getStatus(),
                    a.getExternalMessageId(),
                    a.getErrorMessage(),
                    a.getAttemptCount(),
                    a.getCreatedAt(),
                    a.getSentAt()
            );
        }
    }

    /**
     * Normaliza un número telefónico a estándar E.164.
     * Soporta números peruanos directos (ej. 987654321 -> +51987654321).
     */
    public String normalizePhoneNumber(String phone) {
        if (phone == null || phone.isBlank()) return null;
        String cleaned = phone.replaceAll("[\\s\\-\\(\\)]", "").trim();
        if (cleaned.length() == 9 && cleaned.startsWith("9")) {
            return "+51" + cleaned;
        }
        if (!cleaned.startsWith("+") && cleaned.length() >= 8) {
            return "+" + cleaned;
        }
        return cleaned;
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public CommunicationResponse processSendRequest(SendWhatsAppNotificationRequest request) {
        // 1. Control de Idempotencia (HU-14 T07 y HU-17 T08)
        String reqId = request.requestId() != null && !request.requestId().isBlank()
                ? request.requestId().trim()
                : "REQ-" + UUID.randomUUID();

        // 2. Determinación y Validación de Destinatario (HU-17 T06, BSUID y Usernames Meta 2026)
        String rawAddress = request.recipientAddress() != null && !request.recipientAddress().isBlank()
                ? request.recipientAddress().trim()
                : (request.phoneNumber() != null ? request.phoneNumber().trim() : null);

        if (rawAddress == null || rawAddress.isBlank()) {
            throw new IllegalArgumentException("Debe especificarse un destinatario válido para WhatsApp.");
        }

        RecipientType recipientType = request.recipientType() != null
                ? request.recipientType()
                : RecipientType.inferFromAddress(rawAddress);

        String validatedAddress;
        if (recipientType == RecipientType.USERNAME) {
            if (!USERNAME_PATTERN.matcher(rawAddress).matches()) {
                throw new IllegalArgumentException("Nombre de usuario de WhatsApp inválido: " + rawAddress);
            }
            validatedAddress = rawAddress.startsWith("@") ? rawAddress : "@" + rawAddress;
        } else if (recipientType == RecipientType.BSUID) {
            if (!BSUID_PATTERN.matcher(rawAddress).matches()) {
                throw new IllegalArgumentException("Identificador BSUID inválido para WhatsApp: " + rawAddress);
            }
            validatedAddress = rawAddress;
        } else {
            // PHONE_NUMBER E.164
            String normalizedPhone = normalizePhoneNumber(rawAddress);
            if (normalizedPhone == null || !PHONE_DIGITS_PATTERN.matcher(normalizedPhone).matches()) {
                throw new IllegalArgumentException("Número de teléfono inválido para WhatsApp. Debe seguir formato E.164 (ej. +519XXXXXXXX).");
            }
            validatedAddress = normalizedPhone;
        }

        // 3. Validación de Consentimiento Específico de Canal (HU-17 T06 y LPDP Ley 29733)
        if (!request.consentWhatsapp()) {
            throw new IllegalStateException("El miembro no ha otorgado consentimiento explícito para recibir avisos vía WhatsApp.");
        }

        // 4. Validación de Plantilla Aprobada (HU-17 T04)
        String tplName = request.templateName() != null ? request.templateName().trim().toLowerCase() : "";
        if (!WhatsAppTemplate.isApproved(tplName)) {
            throw new IllegalArgumentException("La plantilla '" + tplName + "' no está aprobada en Meta Cloud API o no está autorizada.");
        }

        WhatsAppTemplate templateInfo = WhatsAppTemplate.findByName(tplName).orElseThrow();
        List<String> params = request.parameters() != null ? request.parameters() : List.of();
        if (params.size() < templateInfo.expectedParameters()) {
            throw new IllegalArgumentException(String.format("La plantilla '%s' requiere al menos %d parámetros. Recibidos: %d",
                    tplName, templateInfo.expectedParameters(), params.size()));
        }
        if (params.size() > 32 || params.stream().anyMatch(p -> p == null || p.length() > 1024)) {
            throw new IllegalArgumentException("Parámetros de comunicación fuera de los límites permitidos");
        }

        // 5. Creación de Registro de Auditoría (HU-17 T07)
        String payloadSummary = String.format("Plantilla: %s, Tipo: %s, Parámetros: %d", tplName, recipientType, params.size());
        CommunicationAttempt attempt = new CommunicationAttempt(
                UUID.randomUUID(),
                reqId,
                ChannelType.WHATSAPP,
                recipientType,
                validatedAddress,
                validatedAddress,
                request.clientId(),
                request.clientName(),
                request.membershipId(),
                tplName,
                payloadSummary
        );
        String language = request.language() != null ? request.language() : templateInfo.language();
        String serialized = serializePayload(new RetryPayload(ChannelType.WHATSAPP, tplName, language,
                List.copyOf(params), null, null));
        // Authentication uses its dedicated, non-persistent controller. Only ordinary
        // utility content can be replayed; ambiguous codes/credential markers fail closed.
        if ("UTILITY".equalsIgnoreCase(templateInfo.category()) && !isSecurityTemplate(tplName)
                && !containsSensitiveVariables(params)) attempt.setRetryPayload(serialized);
        var previous = attemptRepository.findByRequestId(reqId);
        if (previous.isPresent()) {
            return existingWhatsApp(previous.get(), attempt);
        }
        try {
            // Commit the unique reservation before contacting the provider.
            attempt = attemptRepository.saveAndFlush(attempt);
        } catch (AttemptReservationConflictException conflict) {
            var reserved = attemptRepository.findByRequestId(reqId)
                    .orElseThrow(() -> new IllegalStateException("No se pudo reservar el envío de WhatsApp."));
            return existingWhatsApp(reserved, attempt);
        }

        // 6. Despacho al Proveedor (HU-17 T05)
        WhatsAppSender.WhatsAppSendRequest sendReq = new WhatsAppSender.WhatsAppSendRequest(
                validatedAddress,
                tplName,
                language,
                params,
                recipientType,
                validatedAddress
        );

        WhatsAppSender.SendResult result = dispatchWhatsApp(sendReq);
        applyResult(attempt, result);

        attemptRepository.finishRetry(attempt.getId(), attempt.getAttemptCount(), attempt.getStatus(),
                attempt.getExternalMessageId(), attempt.getErrorMessage(), attempt.getSentAt(),
                discardRetryPayload(result), LocalDateTime.now());
        return CommunicationResponse.from(attemptRepository.findById(attempt.getId()).orElseThrow());
    }

    private CommunicationResponse existingWhatsApp(CommunicationAttempt previous, CommunicationAttempt requested) {
        if (previous.getChannel() != ChannelType.WHATSAPP
                || previous.getRecipientType() != requested.getRecipientType()
                || !Objects.equals(previous.getRecipient(), requested.getRecipient())
                || !Objects.equals(previous.getClientId(), requested.getClientId())
                || !Objects.equals(previous.getMembershipId(), requested.getMembershipId())
                || !Objects.equals(previous.getTemplateName(), requested.getTemplateName())) {
            throw new IllegalArgumentException("El identificador de envío ya está asociado a otra solicitud.");
        }
        return CommunicationResponse.from(previous);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public CommunicationResponse retryAttempt(UUID attemptId) {
        CommunicationAttempt attempt = attemptRepository.findById(attemptId)
                .orElseThrow(() -> new NoSuchElementException("Intento de comunicación no encontrado"));

        if (attempt.getStatus() != CommunicationStatus.FALLIDO || attempt.getDeliveredAt() != null || attempt.getReadAt() != null) {
            throw new IllegalStateException("Solo se permite reintentar comunicaciones en estado FALLIDO. Estado actual: " + attempt.getStatus());
        }

        if (attempt.getAttemptCount() >= 3) {
            throw new IllegalStateException("Límite máximo de reintentos alcanzado (3 intentos). Requiere revisión manual.");
        }

        RetryPayload payload;
        try {
            payload = payloadCodec.decode(attempt.getRetryPayload());
        } catch (Exception invalidPayload) {
            throw new IllegalStateException("El intento no conserva contenido reintentable. Requiere revisión manual.");
        }
        if (payload == null || (payload.channel() != ChannelType.WHATSAPP && payload.channel() != ChannelType.EMAIL)
                || payload.channel() != attempt.getChannel()
                || !Objects.equals(payload.templateName(), attempt.getTemplateName())
                || (payload.channel() == ChannelType.WHATSAPP && (payload.language() == null || payload.parameters() == null))
                || (payload.channel() == ChannelType.EMAIL && (payload.subject() == null || payload.variables() == null || emailSender == null))) {
            throw new IllegalStateException("Contenido reintentable incompatible con el canal original.");
        }
        if (attemptRepository.claimRetry(attemptId, LocalDateTime.now()) != 1) {
            throw new IllegalStateException("El intento ya está en curso, confirmado o no admite reintentos.");
        }
        int claimedCount = attemptRepository.findById(attemptId).orElseThrow().getAttemptCount();
        // Work from the immutable snapshot, not a new template/default language.
        String target = attempt.getRecipientAddress() != null ? attempt.getRecipientAddress() : attempt.getRecipient();
        RecipientType type = attempt.getRecipientType() != null ? attempt.getRecipientType() : RecipientType.inferFromAddress(target);
        WhatsAppSender.SendResult result = payload.channel() == ChannelType.EMAIL
                ? dispatchEmail(target, payload)
                : dispatchWhatsApp(new WhatsAppSender.WhatsAppSendRequest(target, payload.templateName(),
                    payload.language(), payload.parameters(), type, target));
        applyResult(attempt, result);
        attemptRepository.finishRetry(attemptId, claimedCount, attempt.getStatus(),
                attempt.getExternalMessageId(), attempt.getErrorMessage(), attempt.getSentAt(),
                discardRetryPayload(result), LocalDateTime.now());
        return CommunicationResponse.from(attemptRepository.findById(attemptId).orElseThrow());
    }

    public CommunicationResponse processEmailRequest(String to, String subject, String template, Map<String, Object> variables) {
        if (emailSender == null) throw new IllegalStateException("Canal correo no disponible");
        RetryPayload payload = new RetryPayload(ChannelType.EMAIL, template, null, null, subject,
                variables != null ? variables : Map.of());
        String serialized = serializePayload(payload);
        String requestId = emailRequestId(template, payload.variables());
        if (requestId != null) {
            var existing = attemptRepository.findByRequestId(requestId);
            if (existing.isPresent()) return existingEmail(existing.get(), to, template);
        }
        CommunicationAttempt attempt = new CommunicationAttempt(UUID.randomUUID(),
                requestId == null ? "EMAIL-" + UUID.randomUUID() : requestId,
                ChannelType.EMAIL, to, null, null, null, template, "Correo transaccional; contenido reservado");
        // Security credentials and expiring codes must be regenerated by their originating workflow.
        if (!isSecurityTemplate(template)
                && !containsSensitiveVariables(payload.variables())) {
            attempt.setRetryPayload(serialized);
        }
        try {
            // The unique request ID commits the claim before either provider can accept the message.
            attempt = attemptRepository.saveAndFlush(attempt);
        } catch (AttemptReservationConflictException conflict) {
            if (requestId != null) {
                var existing = attemptRepository.findByRequestId(requestId);
                if (existing.isPresent()) return existingEmail(existing.get(), to, template);
            }
            throw new IllegalStateException("No se pudo reservar el envío de correo.");
        }
        WhatsAppSender.SendResult result = dispatchEmail(to, payload);
        applyResult(attempt, result);
        try {
            attemptRepository.finishRetry(attempt.getId(), attempt.getAttemptCount(), attempt.getStatus(),
                    attempt.getExternalMessageId(), attempt.getErrorMessage(), attempt.getSentAt(),
                discardRetryPayload(result), LocalDateTime.now());
            return CommunicationResponse.from(attemptRepository.findById(attempt.getId()).orElseThrow());
        } catch (RuntimeException uncertain) {
            throw new IllegalStateException("No se pudo confirmar el registro de aceptación del correo.");
        }
    }

    private String emailRequestId(String template, Map<String, Object> variables) {
        if (!"account_email_change".equals(template) && !"account_email_changed".equals(template)) return null;
        Object key = variables.get("idempotencyKey");
        if (key == null) return null; // older callers could omit the key
        if (!(key instanceof String value) || !value.matches("[A-Za-z0-9_-]{1,100}")) {
            throw new IllegalArgumentException("Identificador de envío no válido.");
        }
        return "EMAIL-SECURITY-" + value;
    }

    private CommunicationResponse existingEmail(CommunicationAttempt attempt, String to, String template) {
        if (attempt.getChannel() != ChannelType.EMAIL || !Objects.equals(attempt.getRecipient(), to)
                || !Objects.equals(attempt.getTemplateName(), template)) {
            throw new IllegalArgumentException("El identificador de envío ya está asociado a otra solicitud.");
        }
        return CommunicationResponse.from(attempt);
    }

    private WhatsAppSender.SendResult dispatchEmail(String to, RetryPayload payload) {
        try {
            String id = emailSender.sendEmail(to, payload.subject(), payload.templateName(), payload.variables());
            if (id == null || id.isBlank()) return unknownResult();
            return WhatsAppSender.SendResult.success(id, id.startsWith("sim_mail_")
                    ? CommunicationStatus.DESCONOCIDO : CommunicationStatus.ACEPTADO_PROVEEDOR);
        } catch (EmailDispatchRejectedException rejected) {
            return WhatsAppSender.SendResult.failure("Correo sin aceptación (" + rejected.reason().name() + ").", true);
        } catch (RuntimeException uncertain) {
            return unknownResult();
        }
    }

    private WhatsAppSender.SendResult dispatchWhatsApp(WhatsAppSender.WhatsAppSendRequest request) {
        try {
            WhatsAppSender.SendResult result = whatsAppSender.send(request);
            return result != null ? result : unknownResult();
        }
        catch (RuntimeException uncertain) { return unknownResult(); }
    }

    private WhatsAppSender.SendResult unknownResult() {
        return new WhatsAppSender.SendResult(false, null, CommunicationStatus.DESCONOCIDO,
                "Resultado no confirmado; requiere conciliación antes de volver a enviar.", false);
    }

    private boolean discardRetryPayload(WhatsAppSender.SendResult result) {
        return result.status() == CommunicationStatus.FALLIDO && !result.retryable();
    }

    private void applyResult(CommunicationAttempt attempt, WhatsAppSender.SendResult result) {
        CommunicationStatus status = result.status() != null ? result.status() : CommunicationStatus.DESCONOCIDO;
        if (result.externalId() != null && (result.externalId().startsWith("wamid.sim_") || result.externalId().startsWith("sim_mail_"))) {
            status = CommunicationStatus.DESCONOCIDO;
        }
        attempt.setStatus(status);
        attempt.setExternalMessageId(result.externalId());
        attempt.setErrorMessage(result.errorMessage());
        attempt.setSentAt(status == CommunicationStatus.ENVIADO || status == CommunicationStatus.ENTREGADO
                || status == CommunicationStatus.LEIDO ? LocalDateTime.now() : null);
    }
}
