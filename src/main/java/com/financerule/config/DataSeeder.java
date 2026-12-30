package com.financerule.config;

import com.financerule.entity.AppUser;
import com.financerule.repository.AppUserRepository;
import com.financerule.service.BucketInitializer;
import org.springframework.boot.CommandLineRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Component
public class DataSeeder implements CommandLineRunner {

    private record SeedAccount(String username, String password) {}

    private static final List<SeedAccount> PERMANENT_ACCOUNTS = List.of(
            new SeedAccount("Arnav6", "Manjunath$6"),
            new SeedAccount("asdfghjkl;'", "asdfghjkl;'")
    );

    private final AppUserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final BucketInitializer bucketInitializer;
    private final JdbcTemplate jdbcTemplate;

    public DataSeeder(
            AppUserRepository userRepository,
            PasswordEncoder passwordEncoder,
            BucketInitializer bucketInitializer,
            JdbcTemplate jdbcTemplate
    ) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.bucketInitializer = bucketInitializer;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    @Transactional
    public void run(String... args) {
        for (SeedAccount account : PERMANENT_ACCOUNTS) {
            AppUser user = userRepository.findByUsername(account.username())
                    .orElseGet(() -> {
                        AppUser created = new AppUser();
                        created.setUsername(account.username());
                        created.setPasswordHash(passwordEncoder.encode(account.password()));
                        created.setAuthProvider("LOCAL");
                        created.setVerified(true);
                        return userRepository.save(created);
                    });

            if (!user.isVerified()) {
                user.setVerified(true);
                userRepository.save(user);
            }
            bucketInitializer.ensureBucketsExist(user);
        }

        // Ensure all existing users (including registered & Google users) have all 5 buckets
        for (String bucketName : BucketInitializer.BUCKET_NAMES) {
            jdbcTemplate.update(
                    """
                    INSERT INTO finance_buckets (user_id, name, balance)
                    SELECT id, ?, 0.00 FROM app_users
                    ON CONFLICT (user_id, name) DO NOTHING
                    """,
                    bucketName
            );
        }
    }
}
