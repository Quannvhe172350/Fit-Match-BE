package com.fitmatch.config;

import com.fitmatch.service.EmailService;
import com.fitmatch.service.impl.LoggingEmailService;
import com.fitmatch.service.impl.SmtpEmailService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.util.Assert;

@Configuration
public class EmailServiceConfig {

    @Bean
    @ConditionalOnProperty(name = "spring.mail.host")
    public EmailService smtpEmailService(
            JavaMailSender mailSender,
            @Value("${spring.mail.host}") String smtpHost,
            @Value("${app.mail.from:noreply@fitmatch.app}") String from,
            @Value("${app.frontend-url:http://localhost:3000}") String frontendUrl) {
        Assert.hasText(smtpHost, "spring.mail.host must be configured for SMTP delivery");
        return new SmtpEmailService(mailSender, from, frontendUrl);
    }

    @Bean
    @Profile("!prod & !production & (local | dev | test)")
    @ConditionalOnMissingBean(EmailService.class)
    public EmailService loggingEmailService() {
        return new LoggingEmailService();
    }
}
