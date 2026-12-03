package com.financerule.service;

import com.financerule.entity.AppUser;
import com.financerule.entity.OtpVerification;
import com.financerule.exception.ApiException;
import com.financerule.repository.AppUserRepository;
import com.financerule.repository.OtpVerificationRepository;
import com.financerule.security.JwtService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

@Service
public class AuthService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int OTP_EXPIRY_MINUTES = 10;
    private static final int MAX_VERIFIED_USER_CACHE = 200;
    private final Set<Long> bucketsVerifiedUsers = Collections.newSetFromMap(
            Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Long, Boolean> eldest) {
                    return size() > MAX_VERIFIED_USER_CACHE;
                }
            })
    );

    private final AppUserRepository userRepository;
    private final OtpVerificationRepository otpRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final EmailService emailService;
    private final BucketInitializer bucketInitializer;
    private final RestClient restClient;
    private final String googleClientId;

    public AuthService(
            AppUserRepository userRepository,
            OtpVerificationRepository otpRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            EmailService emailService,
            BucketInitializer bucketInitializer,
            @Value("${app.google.client-id:}") String googleClientId
    ) {
        this.userRepository = userRepository;
        this.otpRepository = otpRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.emailService = emailService;
        this.bucketInitializer = bucketInitializer;
        this.restClient = RestClient.create();
        this.googleClientId = googleClientId;
    }

    public String getGoogleClientId() {
        return googleClientId == null ? "" : googleClientId.trim();
    }

    @Transactional
    public Map<String, Object> register(String username, String email, String password) {
        String trimmedUser = username.trim();
        String trimmedEmail = email.trim().toLowerCase();

        if (userRepository.existsByUsername(trimmedUser)) {
            throw new ApiException(HttpStatus.CONFLICT, "Username is already taken.");
        }
        if (userRepository.existsByEmailIgnoreCase(trimmedEmail)) {
            throw new ApiException(HttpStatus.CONFLICT, "Email is already registered.");
        }

        AppUser user = new AppUser();
        user.setUsername(trimmedUser);
        user.setEmail(trimmedEmail);
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setAuthProvider("LOCAL");
        user.setVerified(false);
        userRepository.save(user);

        String otp = createAndSaveOtp(trimmedEmail, "REGISTER");
        emailService.sendOtpEmail(trimmedEmail, otp, "REGISTER");

        return Map.of(
                "message", "Registration successful. Please verify the 6-digit OTP sent to your email.",
                "email", trimmedEmail
        );
    }

    @Transactional
    public Map<String, Object> verifyRegistrationOtp(String email, String otpCode) {
        String trimmedEmail = email.trim().toLowerCase();
        OtpVerification otp = otpRepository
                .findTopByEmailIgnoreCaseAndPurposeAndUsedFalseOrderByCreatedAtDesc(trimmedEmail, "REGISTER")
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "No pending OTP found for this email."));

        validateOtp(otp, otpCode.trim());
        otp.setUsed(true);
        otpRepository.save(otp);

        AppUser user = userRepository.findByEmailIgnoreCase(trimmedEmail)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "User not found."));
        user.setVerified(true);
        userRepository.save(user);

        bucketInitializer.ensureBucketsExist(user);
        return buildAuthResponse(user);
    }

    @Transactional
    public Map<String, Object> resendOtp(String email, String purpose) {
        String trimmedEmail = email.trim().toLowerCase();
        String normalizedPurpose = "RESET_PASSWORD".equalsIgnoreCase(purpose) ? "RESET_PASSWORD" : "REGISTER";

        AppUser user = userRepository.findByEmailIgnoreCase(trimmedEmail)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "No account found with this email."));

        if ("REGISTER".equals(normalizedPurpose) && user.isVerified()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Account is already verified. Please log in.");
        }

        String otp = createAndSaveOtp(trimmedEmail, normalizedPurpose);
        emailService.sendOtpEmail(trimmedEmail, otp, normalizedPurpose);
        return Map.of("message", "A new 6-digit OTP has been sent to your email.");
    }

    public Map<String, Object> login(String identifier, String password) {
        AppUser user = userRepository.findByUsernameOrEmail(identifier.trim())
                .or(() -> userRepository.findByUsername(identifier))
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Invalid username or password."));

        if (user.getPasswordHash() == null || !passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Invalid username or password.");
        }

        if (!user.isVerified()) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Account not verified. Please verify your email OTP first.");
        }

        if (bucketsVerifiedUsers.add(user.getId())) {
            bucketInitializer.ensureBucketsExist(user);
        }
        return buildAuthResponse(user);
    }

    @Transactional
    public Map<String, Object> forgotPassword(String email) {
        String trimmedEmail = email.trim().toLowerCase();
        AppUser user = userRepository.findByEmailIgnoreCase(trimmedEmail)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "No account found with that email."));

        String otp = createAndSaveOtp(trimmedEmail, "RESET_PASSWORD");
        emailService.sendOtpEmail(trimmedEmail, otp, "RESET_PASSWORD");

        return Map.of("message", "Password reset OTP sent to your email.");
    }

    @Transactional
    public Map<String, Object> resetPassword(String email, String otpCode, String newPassword) {
        String trimmedEmail = email.trim().toLowerCase();
        OtpVerification otp = otpRepository
                .findTopByEmailIgnoreCaseAndPurposeAndUsedFalseOrderByCreatedAtDesc(trimmedEmail, "RESET_PASSWORD")
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "No pending reset OTP found."));

        validateOtp(otp, otpCode.trim());
        otp.setUsed(true);
        otpRepository.save(otp);

        AppUser user = userRepository.findByEmailIgnoreCase(trimmedEmail)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "User not found."));
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        user.setVerified(true);
        userRepository.save(user);

        return Map.of("message", "Password has been reset successfully. You can now log in.");
    }

    @Transactional
    @SuppressWarnings("unchecked")
    public Map<String, Object> loginWithGoogle(String idToken) {
        if (!StringUtils.hasText(googleClientId)) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Google Sign-In is not configured.");
        }

        Map<String, Object> tokenInfo;
        try {
            tokenInfo = restClient.get()
                    .uri("https://oauth2.googleapis.com/tokeninfo?id_token={token}", idToken)
                    .retrieve()
                    .body(Map.class);
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Invalid Google ID token.");
        }

        if (tokenInfo == null || !googleClientId.trim().equals(tokenInfo.get("aud"))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Google token audience mismatch.");
        }
        if (!"true".equals(String.valueOf(tokenInfo.get("email_verified")))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Google email is not verified.");
        }

        String sub = String.valueOf(tokenInfo.get("sub"));
        String email = String.valueOf(tokenInfo.get("email")).toLowerCase();
        String name = tokenInfo.get("name") != null ? String.valueOf(tokenInfo.get("name")) : email.split("@")[0];

        AppUser user = userRepository.findByGoogleSub(sub)
                .or(() -> userRepository.findByEmailIgnoreCase(email))
                .orElseGet(() -> createGoogleUser(sub, email, name));

        if (user.getGoogleSub() == null) {
            user.setGoogleSub(sub);
        }
        user.setVerified(true);
        userRepository.save(user);

        bucketInitializer.ensureBucketsExist(user);
        return buildAuthResponse(user);
    }

    private AppUser createGoogleUser(String sub, String email, String displayName) {
        String baseUsername = displayName.replaceAll("[^a-zA-Z0-9_]", "");
        if (baseUsername.isBlank()) {
            baseUsername = "user";
        }
        if (baseUsername.length() > 30) {
            baseUsername = baseUsername.substring(0, 30);
        }
        String candidate = baseUsername;
        int suffix = 1;
        while (userRepository.existsByUsername(candidate)) {
            candidate = baseUsername + suffix++;
        }

        AppUser user = new AppUser();
        user.setUsername(candidate);
        user.setEmail(email);
        user.setGoogleSub(sub);
        user.setAuthProvider("GOOGLE");
        user.setVerified(true);
        return userRepository.save(user);
    }

    private String createAndSaveOtp(String email, String purpose) {
        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        OtpVerification otp = new OtpVerification();
        otp.setEmail(email);
        otp.setOtpCode(code);
        otp.setPurpose(purpose);
        otp.setExpiresAt(Instant.now().plus(OTP_EXPIRY_MINUTES, ChronoUnit.MINUTES));
        otp.setUsed(false);
        otpRepository.save(otp);
        return code;
    }

    private void validateOtp(OtpVerification otp, String code) {
        if (otp.getExpiresAt().isBefore(Instant.now())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "OTP has expired. Please request a new code.");
        }
        if (!otp.getOtpCode().equals(code)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid OTP code.");
        }
    }

    private Map<String, Object> buildAuthResponse(AppUser user) {
        String token = jwtService.generateToken(user.getId(), user.getUsername());
        return Map.of(
                "token", token,
                "username", user.getUsername(),
                "email", user.getEmail() != null ? user.getEmail() : ""
        );
    }
}
