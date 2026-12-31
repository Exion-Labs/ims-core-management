package com.ims.common.email;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component("imsMailProperties")
public class MailProperties {

    private final String from;
    private final String fromName;
    private final String replyTo;
    private final String portalBaseUrl;

    public MailProperties(
            @Value("${ims.mail.from}") String from,
            @Value("${ims.mail.from-name}") String fromName,
            @Value("${ims.mail.reply-to:}") String replyTo,
            @Value("${ims.mail.portal-base-url}") String portalBaseUrl
    ) {
        this.from = from.trim();
        this.fromName = fromName.trim();
        this.replyTo = replyTo.trim();
        this.portalBaseUrl = portalBaseUrl.trim().replaceAll("/+$", "");
    }

    public String from() {
        return from;
    }

    public String fromName() {
        return fromName;
    }

    public String replyTo() {
        return replyTo;
    }

    /** Links are always built from configuration, never from request headers. */
    public String portalBaseUrl() {
        return portalBaseUrl;
    }
}
