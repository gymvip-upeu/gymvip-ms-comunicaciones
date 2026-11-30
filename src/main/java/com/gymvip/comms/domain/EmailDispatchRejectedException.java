package com.gymvip.comms.domain;

/** A provider explicitly rejected the email; no delivery was accepted. */
public class EmailDispatchRejectedException extends IllegalStateException {
    public EmailDispatchRejectedException(String message) { super(message); }
}
