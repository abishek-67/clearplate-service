package com.clearplate.clearance.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.clearplate.clearance.auth.Role;
import com.clearplate.clearance.auth.User;
import io.jsonwebtoken.JwtException;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JwtServiceTest {

    private static final String TEST_SECRET = "test-clearplate-jwt-secret-key-at-least-32-bytes";

    @Test
    void generateAndParseToken_roundTripsClaims() {
        JwtService jwtService = new JwtService(new JwtProperties(TEST_SECRET, 60, 7));
        UUID userId = UUID.randomUUID();
        User user = new User(userId, "chef@clearplate.io", "hash", "Chef Ada", Role.STORE_OWNER, Instant.now());

        String token = jwtService.generateAccessToken(user);
        AuthenticatedUser parsed = jwtService.parseAndValidate(token);

        assertThat(parsed.id()).isEqualTo(userId);
        assertThat(parsed.email()).isEqualTo("chef@clearplate.io");
        assertThat(parsed.role()).isEqualTo(Role.STORE_OWNER);
        assertThat(jwtService.getAccessTokenExpirationSeconds()).isEqualTo(3600L);
    }

    @Test
    void parseAndValidate_rejectsTamperedToken() {
        JwtService jwtService = new JwtService(new JwtProperties(TEST_SECRET, 60, 7));
        User user = new User(UUID.randomUUID(), "user@clearplate.io", "hash", "User", Role.CUSTOMER, Instant.now());

        String token = jwtService.generateAccessToken(user);
        String tampered = token.substring(0, token.length() - 4) + "XXXX";

        assertThatThrownBy(() -> jwtService.parseAndValidate(tampered))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void parseAndValidate_rejectsDifferentSigningKey() {
        JwtService issuer = new JwtService(new JwtProperties(TEST_SECRET, 60, 7));
        JwtService verifier = new JwtService(
                new JwtProperties("another-completely-different-secret-key-32bytes", 60, 7));
        User user = new User(UUID.randomUUID(), "user@clearplate.io", "hash", "User", Role.CUSTOMER, Instant.now());

        String token = issuer.generateAccessToken(user);

        assertThatThrownBy(() -> verifier.parseAndValidate(token))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void parseAndValidate_rejectsExpiredToken() {
        JwtService jwtService = new JwtService(new JwtProperties(TEST_SECRET, -1, 7));
        User user = new User(UUID.randomUUID(), "user@clearplate.io", "hash", "User", Role.CUSTOMER, Instant.now());

        String expiredToken = jwtService.generateAccessToken(user);

        assertThatThrownBy(() -> jwtService.parseAndValidate(expiredToken))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void constructor_rejectsShortSecret() {
        assertThatThrownBy(() -> new JwtService(new JwtProperties("too-short", 60, 7)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least 32 bytes");
    }
}
