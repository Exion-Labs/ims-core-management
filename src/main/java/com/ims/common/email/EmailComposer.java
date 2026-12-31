package com.ims.common.email;

import java.util.Optional;
import java.util.UUID;

/**
 * Implemented by the module that owns a template. Invoked by EmailDispatcher immediately before sending,
 * inside a transaction, so that single-use tokens can be created without ever being stored in plain text.
 */
public interface EmailComposer {
    boolean supports(EmailTemplate template);

    /** Returns empty when the recipient is no longer eligible, in which case the email is skipped. */
    Optional<EmailMessage> compose(EmailTemplate template, UUID tenantId, UUID userId);
}
