package com.gymvip.comms.infrastructure;

import com.gymvip.comms.domain.EmailDispatchRejectedException;
import com.gymvip.comms.domain.EmailSender;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.gymvip.comms.domain.EmailDispatchRejectedException.Reason.*;

@Component
public class SmtpEmailSender implements EmailSender {
    private static final Logger log = LoggerFactory.getLogger(SmtpEmailSender.class);
    private final boolean demoConfigured;
    private final boolean productionConfigured;
    private final InternetAddress from;
    private final JavaMailSenderImpl mail;

    @Autowired
    public SmtpEmailSender(@Value("${email.smtp.host:}") String host,
                           @Value("${email.smtp.port:587}") String port,
                           @Value("${email.smtp.username:}") String username,
                           @Value("${email.smtp.password:}") String password,
                           @Value("${email.smtp.from:}") String from,
                           @Value("${email.smtp.tls:true}") String tls,
                           Environment environment) {
        this(host, port, username, password, from, tls,
                Set.of(environment.getActiveProfiles()).contains("mailpit-demo"), new JavaMailSenderImpl());
    }

    SmtpEmailSender(String host, String port, String username, String password, String from, String tls,
                    boolean demoProfile, JavaMailSenderImpl mail) {
        this.mail = mail;
        this.from = parseAddress(from);
        int portNumber = portNumber(port);
        boolean startTls = "true".equalsIgnoreCase(tls);
        demoConfigured = demoProfile && Set.of("127.0.0.1", "::1").contains(host) && portNumber > 0
                && "false".equalsIgnoreCase(tls) && username.isBlank() && password.isBlank()
                && this.from != null && syntheticAddress(this.from);
        productionConfigured = !demoProfile && host.matches("[A-Za-z0-9.:-]+") && portNumber > 0
                && !username.isBlank() && !password.isBlank() && startTls && this.from != null
                && ResendEmailSender.usableSender(from);
        if (!demoConfigured && !productionConfigured) return;
        mail.setHost(host);
        mail.setPort(portNumber);
        if (productionConfigured) {
            mail.setUsername(username);
            mail.setPassword(password);
        }
        var properties = mail.getJavaMailProperties();
        properties.setProperty("mail.smtp.auth", Boolean.toString(productionConfigured));
        properties.setProperty("mail.smtp.starttls.enable", Boolean.toString(productionConfigured));
        properties.setProperty("mail.smtp.starttls.required", Boolean.toString(productionConfigured));
        properties.setProperty("mail.smtp.ssl.checkserveridentity", Boolean.toString(productionConfigured));
        properties.setProperty("mail.smtp.connectiontimeout", "2000");
        properties.setProperty("mail.smtp.timeout", "3000");
        properties.setProperty("mail.smtp.writetimeout", "2000");
        properties.setProperty("mail.debug", "false");
    }

    public boolean isDemoConfigured() { return demoConfigured; }
    public boolean isProductionConfigured() { return productionConfigured; }

    @Override
    public String sendEmail(String to, String subject, String template, Map<String, Object> variables) {
        if (!demoConfigured && !productionConfigured) {
            throw new EmailDispatchRejectedException(CONFIGURATION, "SMTP sin configurar.");
        }
        InternetAddress recipient = parseAddress(to);
        if (recipient == null || recipient.getPersonal() != null || subject == null
                || subject.contains("\r") || subject.contains("\n")
                || (demoConfigured && !syntheticAddress(recipient))) {
            throw new EmailDispatchRejectedException(REQUEST_REJECTED, "Datos de correo no válidos.");
        }
        var message = mail.createMimeMessage();
        try {
            var helper = new MimeMessageHelper(message, StandardCharsets.UTF_8.name());
            helper.setFrom(from);
            helper.setTo(recipient);
            helper.setSubject(subject);
            helper.setText(EmailContentRenderer.render(template, variables), true);
        } catch (MessagingException | IllegalArgumentException invalid) {
            throw new EmailDispatchRejectedException(REQUEST_REJECTED, "Datos de correo no válidos.");
        }
        try {
            mail.send(message);
            return "smtp-" + UUID.randomUUID();
        } catch (MailAuthenticationException rejected) {
            log.warn("SMTP dispatch failed: reason=PROVIDER_AUTHORIZATION");
            throw new EmailDispatchRejectedException(PROVIDER_AUTHORIZATION, "SMTP rechazó la autenticación.");
        } catch (MailException uncertain) {
            log.warn("SMTP dispatch failed: reason=UNCONFIRMED");
            throw new IllegalStateException("No se pudo confirmar la aceptación SMTP.");
        }
    }

    private static InternetAddress parseAddress(String address) {
        if (address == null || address.isBlank() || address.contains("\r") || address.contains("\n")) return null;
        try {
            var parsed = InternetAddress.parse(address, true);
            if (parsed.length != 1 || parsed[0].isGroup() || !parsed[0].getAddress().contains("@")) return null;
            parsed[0].validate();
            return parsed[0];
        } catch (AddressException invalid) {
            return null;
        }
    }

    private static boolean syntheticAddress(InternetAddress address) {
        String value = address.getAddress().toLowerCase(Locale.ROOT);
        String domain = value.substring(value.lastIndexOf('@') + 1);
        return domain.endsWith(".test") || domain.endsWith(".invalid")
                || Set.of("example.com", "example.net", "example.org").contains(domain);
    }

    private static int portNumber(String value) {
        try {
            int port = Integer.parseInt(value);
            return port >= 1 && port <= 65535 ? port : 0;
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }
}
