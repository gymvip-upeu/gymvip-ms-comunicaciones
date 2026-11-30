package com.gymvip.comms.infrastructure;

import org.springframework.core.env.Environment;
import java.util.Arrays;

/** Production aliases and active profiles must agree on fail-closed behavior. */
public final class ProductionPolicy {
    private ProductionPolicy() {}
    public static boolean isProduction(String mode, Environment environment) {
        if (hasProductionToken(mode)) return true;
        if (environment == null) return false;
        String[] activeProfiles = environment.getActiveProfiles();
        String[] effectiveProfiles = activeProfiles.length == 0 ? environment.getDefaultProfiles() : activeProfiles;
        return Arrays.stream(effectiveProfiles).anyMatch(ProductionPolicy::hasProductionToken)
                || hasProductionToken(environment.getProperty("comms.mode"));
    }
    private static boolean hasProductionToken(String value) {
        return value != null && Arrays.stream(value.trim().split("[,;\\s]+"))
                .anyMatch(token -> "prod".equalsIgnoreCase(token) || "production".equalsIgnoreCase(token));
    }
}
