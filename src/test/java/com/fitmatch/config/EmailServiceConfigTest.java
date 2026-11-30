package com.fitmatch.config;

import com.fitmatch.service.EmailService;
import com.fitmatch.service.impl.LoggingEmailService;
import com.fitmatch.service.impl.SmtpEmailService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class EmailServiceConfigTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(EmailServiceConfig.class);

    @Test
    void permitsStubOnlyInExplicitDevelopmentOrTestProfile(CapturedOutput output) {
        context.withPropertyValues("spring.profiles.active=test").run(app -> {
            assertThat(app.getBean(EmailService.class)).isInstanceOf(LoggingEmailService.class);
            EmailService email = app.getBean(EmailService.class);
            email.sendVerificationEmail("private-recipient@example.test", "verification-value-for-test");
            email.sendPasswordResetEmail("private-recipient@example.test", "reset-value-for-test");
            email.sendNotificationEmail("private-recipient@example.test", "private-title", "private-body", "/private-link");
        });
        assertThat(output).contains("SMTP is not configured")
                .doesNotContain("private-recipient", "verification-value-for-test", "reset-value-for-test",
                        "private-title", "private-body", "/private-link");
        context.run(app -> assertThat(app).doesNotHaveBean(EmailService.class));
        context.withPropertyValues("spring.profiles.active=prod,test")
                .run(app -> assertThat(app).doesNotHaveBean(EmailService.class));
    }

    @Test
    void usesSmtpInProductionWhenConfigured() {
        context.withPropertyValues("spring.profiles.active=prod", "spring.mail.host=localhost")
                .withBean(JavaMailSenderImpl.class, JavaMailSenderImpl::new)
                .run(app -> assertThat(app.getBean(EmailService.class)).isInstanceOf(SmtpEmailService.class));
    }
}
