package dev.starterkit.integration;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/** Submit plain-text mail using the configured SMTP account and sender. */
@Component
@ConditionalOnProperty(prefix = "starter.integrations.smtp", name = "enabled", havingValue = "true")
public class SmtpNotifier {
    private final JavaMailSender mail;

    public SmtpNotifier(JavaMailSender mail) {
        this.mail = mail;
    }

    public void send(String from, String to, String subject, String text) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(to);
        message.setSubject(subject);
        message.setText(text);
        mail.send(message);
    }
}
