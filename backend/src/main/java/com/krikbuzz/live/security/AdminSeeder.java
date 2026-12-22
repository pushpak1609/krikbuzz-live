package com.krikbuzz.live.security;

import com.krikbuzz.live.user.Role;
import com.krikbuzz.live.user.User;
import com.krikbuzz.live.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.Locale;

@Component
public class AdminSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminSeeder.class);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AppSecurityProperties properties;

    public AdminSeeder(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            AppSecurityProperties properties
    ) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        String rawEmail = properties.adminEmail();
        String rawPassword = properties.adminPassword();

        if (rawEmail == null || rawEmail.isBlank()) {
            throw new IllegalStateException("ADMIN_EMAIL environment variable must be set");
        }
        if (rawPassword == null || rawPassword.isBlank()) {
            throw new IllegalStateException("ADMIN_PASSWORD environment variable must be set");
        }

        String normalizedEmail = rawEmail.trim().toLowerCase(Locale.ROOT);
        if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            log.info("Admin account already exists for configured email");
            return;
        }

        User admin = new User(
                normalizedEmail,
                passwordEncoder.encode(rawPassword),
                properties.adminName().trim(),
                Role.ADMIN
        );
        userRepository.save(admin);
        log.info("Created initial ADMIN account from environment configuration");
    }
}
