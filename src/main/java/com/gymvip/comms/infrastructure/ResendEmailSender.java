package com.gymvip.comms.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.comms.domain.EmailDispatchRejectedException;
import com.gymvip.comms.domain.EmailSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.gymvip.comms.domain.EmailDispatchRejectedException.Reason.*;

/** Adaptador de envío transaccional mediante Resend API. */
@Component("resendEmailSender")
public class ResendEmailSender implements EmailSender {
    private static final Logger log = LoggerFactory.getLogger(ResendEmailSender.class);
    private static final URI API = URI.create("https://api.resend.com/emails");
    private static final ObjectMapper JSON = new ObjectMapper();
    private final String apiKey;
    private final String fromEmail;
    private final HttpClient httpClient;

    @Autowired
    public ResendEmailSender(@Value("${email.resend.api-key:}") String apiKey,
                             @Value("${email.from:}") String fromEmail) {
        this(apiKey, fromEmail, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3)).build());
    }

    ResendEmailSender(String apiKey, String fromEmail, HttpClient httpClient) {
        this.apiKey = apiKey != null ? apiKey.trim() : "";
        this.fromEmail = fromEmail != null ? fromEmail.trim() : "";
        this.httpClient = httpClient;
    }

    public boolean isConfigured() {
        return !apiKey.isBlank() && usableSender(fromEmail);
    }

    // Presence of configuration is not proof of provider authorization or delivery.
    static boolean usableSender(String configured) {
        if (configured == null || configured.contains("\r") || configured.contains("\n")) return false;
        String address = configured.trim();
        if (address.contains("<")) {
            if (!address.endsWith(">") || address.indexOf('<') != address.lastIndexOf('<')) return false;
            address = address.substring(address.indexOf('<') + 1, address.length() - 1).trim();
        }
        if (!address.matches("[^\\s<>@]+@(?:[A-Za-z0-9-]+\\.)+[A-Za-z]{2,}")) return false;
        String domain = address.substring(address.indexOf('@') + 1).toLowerCase(Locale.ROOT);
        return !domain.contains("tu-dominio") && !domain.contains("tu_dominio") && !domain.contains("your-domain")
                && !domain.endsWith(".invalid") && !domain.endsWith(".test") && !domain.endsWith(".example")
                && !Set.of("example.com", "example.org", "example.net", "gmail.com", "outlook.com",
                        "hotmail.com", "yahoo.com").contains(domain);
    }

    @Override
    public String sendEmail(String to, String subject, String template, Map<String, Object> variables) {
        if (!isConfigured()) {
            throw new EmailDispatchRejectedException(CONFIGURATION, "Resend sin configurar.");
        }
        String htmlContent;
        try {
            htmlContent = renderContent(template, variables);
        } catch (IllegalArgumentException invalid) {
            throw new EmailDispatchRejectedException(REQUEST_REJECTED, "Datos de correo no válidos.");
        }
        try {
            String payload = JSON.writeValueAsString(Map.of(
                    "from", fromEmail, "to", List.of(to), "subject", subject, "html", htmlContent));
            var builder = HttpRequest.newBuilder(API)
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(10))
                    .POST(HttpRequest.BodyPublishers.ofString(payload));
            Object idempotency = variables != null ? variables.get("idempotencyKey") : null;
            if (idempotency instanceof String key && key.matches("[A-Za-z0-9_-]{1,100}")) {
                builder.header("Idempotency-Key", key);
            }
            var response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                var body = JSON.readTree(response.body());
                String id = body == null ? null : body.path("id").textValue();
                if (id != null && id.matches("[A-Za-z0-9_.:@-]{1,120}")) return id;
                throw new IllegalStateException("Respuesta de aceptación incompleta.");
            }
            log.warn("Resend dispatch failed: httpStatus={}", status);
            if (status == 401 || status == 403) {
                throw new EmailDispatchRejectedException(PROVIDER_AUTHORIZATION, "Resend rechazó la autorización.");
            }
            if (status == 429) {
                throw new EmailDispatchRejectedException(RATE_LIMITED, "Resend limitó la frecuencia.");
            }
            if (status >= 400 && status < 500 && status != 408 && status != 409) {
                throw new EmailDispatchRejectedException(REQUEST_REJECTED, "Resend rechazó la solicitud.");
            }
            throw new IllegalStateException("Resultado de correo no confirmado.");
        } catch (EmailDispatchRejectedException rejected) {
            throw rejected;
        } catch (ConnectException refused) {
            log.warn("Resend dispatch failed: reason=CONNECTION_REFUSED");
            throw new EmailDispatchRejectedException(CONNECTION_REFUSED, "No se inició una conexión con Resend.");
        } catch (HttpTimeoutException timeout) {
            log.warn("Resend dispatch failed: reason=TIMEOUT_UNKNOWN");
            throw new IllegalStateException("Resend no confirmó la aceptación a tiempo.");
        } catch (Exception uncertain) {
            if (uncertain instanceof InterruptedException) Thread.currentThread().interrupt();
            log.warn("Resend dispatch failed: reason=UNCONFIRMED");
            throw new IllegalStateException("No se pudo confirmar la aceptación de Resend.");
        }
    }

    String renderContent(String template, Map<String, Object> variables) {
        return EmailContentRenderer.render(template, variables);
    }
}
