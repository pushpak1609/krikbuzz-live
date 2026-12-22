package com.krikbuzz.live;

import com.krikbuzz.live.security.AdminSeeder;
import com.krikbuzz.live.security.AppSecurityProperties;
import com.krikbuzz.live.user.Role;
import com.krikbuzz.live.user.User;
import com.krikbuzz.live.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private AppSecurityProperties securityProperties;

    @Autowired
    private AdminSeeder adminSeeder;

    @BeforeEach
    void cleanupNonAdminUsers() {
        userRepository.findAll().stream()
                .filter(u -> !u.getEmail().equalsIgnoreCase(securityProperties.adminEmail()))
                .forEach(userRepository::delete);
    }

    @Test
    void signupAlwaysCreatesFanHashesPasswordWithBcryptAndOmitsPasswordHash() throws Exception {
        String body = """
                {
                  "email": "FanUser@Example.com",
                  "password": "StrongPassword123!",
                  "name": "Ravi Fan",
                  "role": "ADMIN"
                }
                """;

        MvcResult result = mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andExpect(jsonPath("$.user.id").isNumber())
                .andExpect(jsonPath("$.user.email").value("fanuser@example.com"))
                .andExpect(jsonPath("$.user.name").value("Ravi Fan"))
                .andExpect(jsonPath("$.user.role").value("FAN"))
                .andExpect(jsonPath("$.user.passwordHash").doesNotExist())
                .andExpect(jsonPath("$.user.password_hash").doesNotExist())
                .andExpect(jsonPath("$.user.password").doesNotExist())
                .andReturn();

        String rawJson = result.getResponse().getContentAsString();
        assertThat(rawJson).doesNotContain("StrongPassword123!");
        assertThat(rawJson).doesNotContain("$2");

        User saved = userRepository.findByEmailIgnoreCase("fanuser@example.com").orElseThrow();
        assertThat(saved.getRole()).isEqualTo(Role.FAN);
        assertThat(saved.getPasswordHash()).startsWith("$2");
        assertThat(passwordEncoder.matches("StrongPassword123!", saved.getPasswordHash())).isTrue();
    }

    @Test
    void signupDuplicateEmailReturns409CleanJson() throws Exception {
        String body = """
                {
                  "email": "dup@example.com",
                  "password": "StrongPassword123!",
                  "name": "First User"
                }
                """;

        mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "DUP@example.com",
                                  "password": "AnotherPassword123!",
                                  "name": "Second User"
                                }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("email_exists"))
                .andExpect(jsonPath("$.message").isNotEmpty());
    }

    @Test
    void signupInvalidInputReturns400WithFieldErrors() throws Exception {
        mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "not-an-email",
                                  "password": "short",
                                  "name": "   "
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("validation_error"))
                .andExpect(jsonPath("$.fields.email").isNotEmpty())
                .andExpect(jsonPath("$.fields.password").isNotEmpty())
                .andExpect(jsonPath("$.fields.name").isNotEmpty());
    }

    @Test
    void loginWithValidCredentialsReturnsTokenAndUserWithoutHash() throws Exception {
        signupAndReturnToken("player@example.com", "PlayerPass123!", "Virat");

        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "PLAYER@example.com",
                                  "password": "PlayerPass123!"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andExpect(jsonPath("$.user.email").value("player@example.com"))
                .andExpect(jsonPath("$.user.name").value("Virat"))
                .andExpect(jsonPath("$.user.role").value("FAN"))
                .andExpect(jsonPath("$.user.passwordHash").doesNotExist())
                .andReturn();

        assertThat(result.getResponse().getContentAsString()).doesNotContain("PlayerPass123!");
    }

    @Test
    void loginWithWrongPasswordReturns401() throws Exception {
        signupAndReturnToken("wrongpw@example.com", "CorrectPass123!", "Fan");

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "wrongpw@example.com",
                                  "password": "WrongPassword!"
                                }
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_credentials"))
                .andExpect(jsonPath("$.message").value("Invalid email or password"));
    }

    @Test
    void loginWithUnknownEmailReturns401() throws Exception {
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "nobody@example.com",
                                  "password": "SomePassword123!"
                                }
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_credentials"))
                .andExpect(jsonPath("$.message").value("Invalid email or password"));
    }

    @Test
    void simulateRequiresTokenReturns401WhenMissingOrInvalid() throws Exception {
        mockMvc.perform(post("/api/matches/demo/simulate"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("unauthorized"));

        mockMvc.perform(post("/api/matches/demo/simulate")
                        .header("Authorization", "Bearer not-a-valid-jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("unauthorized"));
    }

    @Test
    void simulateReturns403ForFan() throws Exception {
        String fanToken = signupAndReturnToken("fan-only@example.com", "FanPassword123!", "Fan Only");

        mockMvc.perform(post("/api/matches/demo/simulate")
                        .header("Authorization", "Bearer " + fanToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("forbidden"));
    }

    @Test
    void seededAdminCanLoginAndCallSimulateAndSeederIsIdempotent() throws Exception {
        adminSeeder.run(new DefaultApplicationArguments());
        long adminCount = userRepository.findAll().stream()
                .filter(u -> u.getEmail().equalsIgnoreCase(securityProperties.adminEmail()))
                .count();
        assertThat(adminCount).isEqualTo(1);

        String adminToken = loginAndReturnToken(
                securityProperties.adminEmail(),
                securityProperties.adminPassword()
        );

        mockMvc.perform(post("/api/matches/demo/simulate")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("accepted"))
                .andExpect(jsonPath("$.matchId").value("demo"));
    }

    private String signupAndReturnToken(String email, String password, String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "%s",
                                  "password": "%s",
                                  "name": "%s"
                                }
                                """.formatted(email, password, name)))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return json.get("token").asString();
    }

    private String loginAndReturnToken(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "%s",
                                  "password": "%s"
                                }
                                """.formatted(email, password)))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return json.get("token").asString();
    }
}
