package com.krikbuzz.live.auth;

import com.krikbuzz.live.auth.AuthDtos.AuthResponse;
import com.krikbuzz.live.auth.AuthDtos.LoginRequest;
import com.krikbuzz.live.auth.AuthDtos.SignupRequest;
import com.krikbuzz.live.auth.AuthDtos.UserResponse;
import com.krikbuzz.live.security.JwtService;
import com.krikbuzz.live.user.Role;
import com.krikbuzz.live.user.User;
import com.krikbuzz.live.user.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public AuthService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService
    ) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    @Transactional
    public AuthResponse signup(SignupRequest request) {
        String normalizedEmail = normalizeEmail(request.email());
        if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            throw new EmailAlreadyExistsException(normalizedEmail);
        }

        // Public signup always assigns FAN regardless of any extra fields sent in the payload.
        User user = new User(
                normalizedEmail,
                passwordEncoder.encode(request.password()),
                request.name().trim(),
                Role.FAN
        );

        try {
            User saved = userRepository.saveAndFlush(user);
            String token = jwtService.generateToken(saved);
            return new AuthResponse(token, UserResponse.from(saved));
        } catch (DataIntegrityViolationException ex) {
            throw new EmailAlreadyExistsException(normalizedEmail);
        }
    }

    @Transactional(readOnly = true)
    public AuthResponse login(LoginRequest request) {
        String normalizedEmail = normalizeEmail(request.email());
        User user = userRepository.findByEmailIgnoreCase(normalizedEmail)
                .orElseThrow(InvalidCredentialsException::new);

        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new InvalidCredentialsException();
        }

        String token = jwtService.generateToken(user);
        return new AuthResponse(token, UserResponse.from(user));
    }

    private static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
