package com.gymvip.comms.domain;

/** A provider explicitly rejected the email; no delivery was accepted. */
public class EmailDispatchRejectedException extends IllegalStateException {
    public enum Reason {
        CONFIGURATION(true), PROVIDER_AUTHORIZATION(true), CONNECTION_REFUSED(true),
        RATE_LIMITED(false), REQUEST_REJECTED(false);

        private final boolean fallbackEligible;
        Reason(boolean fallbackEligible) { this.fallbackEligible = fallbackEligible; }
        public boolean fallbackEligible() { return fallbackEligible; }
    }

    private final Reason reason;

    public EmailDispatchRejectedException(String message) { this(Reason.REQUEST_REJECTED, message); }
    public EmailDispatchRejectedException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }
    public Reason reason() { return reason; }
}
