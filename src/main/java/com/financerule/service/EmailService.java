package com.financerule.service;

import com.financerule.exception.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
public class EmailService {

    private final JavaMailSender mailSender;
    private final String mailUsername;

    public EmailService(
            JavaMailSender mailSender,
            @Value("${spring.mail.username:}") String mailUsername
    ) {
        this.mailSender = mailSender;
        this.mailUsername = mailUsername;
    }

    public void sendOtpEmail(String toEmail, String otp, String purpose) {
        if (!StringUtils.hasText(mailUsername)) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Email service is not configured (MAIL_USERNAME missing).");
        }
        String subject = "REGISTER".equals(purpose)
                ? "Verify your 25/15/50/10 Finance Rule Manager account"
                : "Password Reset OTP - 25/15/50/10 Finance Rule Manager";

        String body = "Hello,\n\n"
                + "Your 6-digit verification code is: " + otp + "\n\n"
                + "This code expires in 10 minutes.\n"
                + "If you did not request this, please ignore this email.\n\n"
                + "- 25/15/50/10 Finance Rule Manager";

        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom(mailUsername);
            message.setTo(toEmail);
            message.setSubject(subject);
            message.setText(body);
            mailSender.send(message);
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.BAD_GATEWAY,
                    "Failed to send OTP email. Check MAIL_USERNAME / MAIL_PASSWORD configuration.");
        }
    }
}
