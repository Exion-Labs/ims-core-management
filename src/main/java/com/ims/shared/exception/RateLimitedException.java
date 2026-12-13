package com.ims.shared.exception;

public class RateLimitedException extends DomainException {

    public RateLimitedException(String message) {
        super("RATE_LIMITED", message);
    }
}
