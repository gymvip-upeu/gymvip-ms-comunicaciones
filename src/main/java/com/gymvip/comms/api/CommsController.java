package com.gymvip.comms.api;

import com.gymvip.comms.domain.EmailSender;
import com.gymvip.comms.domain.CommunicationStatus;
import com.gymvip.comms.domain.RecipientType;
import com.gymvip.comms.domain.WhatsAppService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/v1/messages")
public class CommsController {

    private static final Pattern TEMPLATE_SLOT = Pattern.compile("\\{\\{([1-9][0-9]*)}}");

    private final EmailSender emailSender;
    private final WhatsAppService whatsAppService;

    public CommsController(EmailSender emailSender, WhatsAppService whatsAppService) {
        this.emailSender = emailSender;
        this.whatsAppService = whatsAppService;
    }

    public record SendEmailRequest(
            @NotBlank(message = "Destinatario obligatorio") @jakarta.validation.constraints.Email
            @jakarta.validation.constraints.Size(max = 150) String to,
            @NotBlank(message = "Asunto obligatorio") String subject,
            String template,
            Map<String, Object> variables
    ) {
        @Override public String toString() { return "SendEmailRequest[datos privados omitidos]"; }
    }

    public record SendWhatsAppMessageRequest(
            String requestId,
            String phoneNumber,
            @NotBlank(message = "Plantilla obligatoria") String templateName,
            String language,
            List<String> parameters,
            Boolean consentWhatsapp,
            UUID clientId,
            String clientName,
            UUID membershipId,
            RecipientType recipientType,
            String recipientAddress
    ) {
        public SendWhatsAppMessageRequest(
                String requestId,
                String phoneNumber,
                String templateName,
                String language,
                List<String> parameters,
                Boolean consentWhatsapp,
                UUID clientId,
                String clientName,
                UUID membershipId
        ) {
            this(requestId, phoneNumber, templateName, language, parameters, consentWhatsapp,
                    clientId, clientName, membershipId, null, null);
        }
    }

    @PostMapping("/email")
    public ResponseEntity<?> sendEmail(@Valid @RequestBody SendEmailRequest request) {
        try {
            var result = whatsAppService.processEmailRequest(request.to(), request.subject(), request.template(), request.variables());
            String deliveryId = result.externalMessageId();
            boolean simulated = deliveryId != null && deliveryId.startsWith("sim_mail_");
            if (!simulated && (deliveryId == null || result.status() != CommunicationStatus.ACEPTADO_PROVEEDOR)) {
                return ResponseEntity.status(502).body(Map.of("status", result.status().name(),
                        "message", "No se confirmó la aceptación del correo.", "id", result.id()));
            }
            return ResponseEntity.ok(Map.of(
                    "status", simulated ? "SIMULATED_DISPATCHED" : "ACEPTADO_PROVEEDOR",
                    "deliveryId", deliveryId,
                    "recipient", request.to(),
                    "id", result.id()
            ));
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().body(Map.of("error", "Solicitud de correo no válida."));
        } catch (RuntimeException uncertain) {
            return ResponseEntity.status(502).body(Map.of("status", "DESCONOCIDO",
                    "message", "No se pudo confirmar el estado del envío."));
        }
    }

    @PostMapping("/whatsapp")
    public ResponseEntity<?> sendWhatsApp(@Valid @RequestBody SendWhatsAppMessageRequest request) {
        try {
            String targetAddress = request.recipientAddress() != null && !request.recipientAddress().isBlank()
                    ? request.recipientAddress().trim()
                    : (request.phoneNumber() != null ? request.phoneNumber().trim() : null);

            if (targetAddress == null || targetAddress.isBlank()) {
                return ResponseEntity.badRequest().body(Map.of(
                        "status", 400,
                        "error", "Bad Request",
                        "message", "Debe indicarse un número de teléfono, BSUID o Username de WhatsApp."
                ));
            }

            RecipientType rType = request.recipientType() != null
                    ? request.recipientType()
                    : RecipientType.inferFromAddress(targetAddress);

            var serviceRequest = new WhatsAppService.SendWhatsAppNotificationRequest(
                    request.requestId(),
                    targetAddress,
                    request.templateName(),
                    request.language() != null ? request.language() : "es",
                    request.parameters(),
                    request.consentWhatsapp() == null || request.consentWhatsapp(),
                    request.clientId(),
                    request.clientName(),
                    request.membershipId(),
                    rType,
                    targetAddress
            );

            WhatsAppService.CommunicationResponse response = whatsAppService.processSendRequest(serviceRequest);
            return ResponseEntity.ok(response);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", 400,
                    "error", "Bad Request",
                    "message", e.getMessage()
            ));
        }
    }

    @GetMapping("/templates")
    public ResponseEntity<?> listTemplates() {
        return ResponseEntity.ok(com.gymvip.comms.domain.WhatsAppTemplate.listAll());
    }

    public record TemplatePreviewRequest(
            @NotBlank(message = "Plantilla obligatoria") String templateName,
            List<String> parameters
    ) {}

    @PostMapping("/templates/preview")
    public ResponseEntity<?> previewTemplate(@Valid @RequestBody TemplatePreviewRequest request) {
        var opt = com.gymvip.comms.domain.WhatsAppTemplate.findByName(request.templateName());
        if (opt.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", 400,
                    "error", "Template Not Found",
                    "message", "La plantilla '" + request.templateName() + "' no está registrada en el catálogo oficial de Meta."
            ));
        }

        var tpl = opt.get();
        String description = tpl.description();
        List<String> params = request.parameters() != null ? request.parameters() : List.of();

        if (params.size() > 32 || params.stream().anyMatch(value -> value == null || value.length() > 1024)) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", 400,
                    "error", "Invalid Parameters",
                    "message", "Parámetros de comunicación fuera de los límites permitidos"
            ));
        }

        String rendered = TEMPLATE_SLOT.matcher(description).replaceAll(match -> {
            int index = Integer.parseInt(match.group(1)) - 1;
            String text = index < params.size() ? params.get(index) : match.group();
            return Matcher.quoteReplacement(text);
        });

        return ResponseEntity.ok(Map.of(
                "templateName", tpl.name(),
                "category", tpl.category(),
                "language", tpl.language(),
                "expectedParameters", tpl.expectedParameters(),
                "receivedParameters", params.size(),
                "previewText", rendered,
                "approved", tpl.approved()
        ));
    }
}
