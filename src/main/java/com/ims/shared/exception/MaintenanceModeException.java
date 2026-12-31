package com.ims.shared.exception;

public class MaintenanceModeException extends DomainException {

    private final long retryAfterSeconds;

    public MaintenanceModeException(long retryAfterSeconds) {
        super("MAINTENANCE_MODE", "The system is unavailable during maintenance. This request was not processed.");
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
