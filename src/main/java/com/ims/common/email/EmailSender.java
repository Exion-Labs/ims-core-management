package com.ims.common.email;

public interface EmailSender {
    void send(EmailMessage message) throws Exception;
}
