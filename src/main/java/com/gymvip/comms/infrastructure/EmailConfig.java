package com.gymvip.comms.infrastructure;

import com.gymvip.comms.domain.EmailDispatchRejectedException;
import com.gymvip.comms.domain.EmailSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.core.env.StandardEnvironment;

import java.util.Map;
import java.util.Set;

@Configuration
public class EmailConfig {
    private static final Logger log = LoggerFactory.getLogger(EmailConfig.class);

    @Autowired
    private Environment environment = new StandardEnvironment();

    @Bean
    @Primary
    public EmailRouting primaryEmailSender(
            @Value("${email.mode:${comms.mode:simulation}}") String mode,
            @Value("${email.provider:simulation}") String provider,
            @Value("${email.fallback-provider:none}") String fallbackProvider,
            ResendEmailSender resend,
            SimulationEmailSender simulation,
            SmtpEmailSender smtp) {
        boolean production = ProductionPolicy.isProduction(mode, environment);
        boolean demoProfile = Set.of(environment.getActiveProfiles()).contains("mailpit-demo");
        if (demoProfile || "demo".equalsIgnoreCase(mode)) {
            if (!production && demoProfile && "demo".equalsIgnoreCase(mode) && "smtp".equalsIgnoreCase(provider)
                    && smtp != null && smtp.isDemoConfigured()) {
                return new EmailRouting(smtp, "SMTP local", "CONFIGURED_REAL", "SANDBOX", true, false);
            }
            return blocked("SMTP local");
        }
        if (!production && "simulation".equalsIgnoreCase(mode)) {
            return new EmailRouting(simulation, "Simulación", "SIMULATION", "SIMULATION", false, false);
        }
        if (!production || "simulation".equalsIgnoreCase(mode) || !"resend".equalsIgnoreCase(provider)) {
            return blocked("resend".equalsIgnoreCase(provider) ? "Resend API" : "Correo");
        }
        boolean smtpConfigured = "smtp".equalsIgnoreCase(fallbackProvider) && smtp != null
                && smtp.isProductionConfigured();
        boolean resendConfigured = resend.isConfigured();
        if (!resendConfigured && !smtpConfigured) return blocked("Resend API");
        EmailSender delegate = smtpConfigured ? (to, subject, template, variables) -> {
            try {
                return resend.sendEmail(to, subject, template, variables);
            } catch (EmailDispatchRejectedException rejected) {
                if (!rejected.reason().fallbackEligible()) throw rejected;
                log.warn("Email fallback selected: reason={}", rejected.reason());
                return smtp.sendEmail(to, subject, template, variables);
            }
        } : resend;
        return new EmailRouting(delegate, "Resend API", "CONFIGURED_REAL", "REAL", resendConfigured, smtpConfigured);
    }

    private EmailRouting blocked(String provider) {
        return new EmailRouting((to, subject, template, variables) -> {
            throw new EmailDispatchRejectedException(EmailDispatchRejectedException.Reason.CONFIGURATION, "Correo sin configurar.");
        }, provider, "UNCONFIGURED", "BLOCKED", false, false);
    }

    public record EmailRouting(EmailSender delegate, String provider, String status, String effectiveMode,
                               boolean primaryConfigurationComplete, boolean fallbackConfigured) implements EmailSender {
        @Override
        public String sendEmail(String to, String subject, String template, Map<String, Object> variables) {
            return delegate.sendEmail(to, subject, template, variables);
        }

        public Map<String, Object> channelStatus() {
            return Map.of("channel", "EMAIL", "enabled", true, "status", status, "provider", provider,
                    "configurationComplete", primaryConfigurationComplete || fallbackConfigured,
                    "primaryConfigurationComplete", primaryConfigurationComplete, "fallbackConfigured", fallbackConfigured,
                    "connectionVerified", false, "effectiveMode", effectiveMode);
        }
    }
}
