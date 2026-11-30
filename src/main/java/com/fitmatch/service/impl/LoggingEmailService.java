package com.fitmatch.service.impl;

import com.fitmatch.service.EmailService;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class LoggingEmailService implements EmailService {

    @Override
    public void sendVerificationEmail(String to, String token) {
        log.info("Verification email skipped because SMTP is not configured");
    }

    @Override
    public void sendPasswordResetEmail(String to, String token) {
        log.info("Password reset email skipped because SMTP is not configured");
    }

    @Override
    public void sendNotificationEmail(String to, String title, String body, String link) {
        log.info("Notification email skipped because SMTP is not configured");
    }
}
