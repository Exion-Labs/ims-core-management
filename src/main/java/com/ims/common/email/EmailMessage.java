package com.ims.common.email;

/**
 * A fully rendered email. May contain a single-use link, so it must never be persisted or logged.
 */
public record EmailMessage(String to, String subject, String html, String text) {

    @Override
    public String toString() {
        return "EmailMessage[redacted]";
    }
}
