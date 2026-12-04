package com.ims.shared.exception;

public class ServiceUnavailableException extends DomainException {

    public ServiceUnavailableException(String message) {
        super("SERVICE_UNAVAILABLE", message);
    }
}
