package com.payshield;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

class JwtFilterTest {
    private static final SecretKey KEY = Keys.hmacShaKeyFor(
            "a-test-secret-longer-than-thirty-two-bytes".getBytes(StandardCharsets.UTF_8));

    private final JwtFilter filter = new JwtFilter(KEY, new ObjectMapper().findAndRegisterModules());

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void validJwtSetsAuthenticatedIdentityAndRole() throws Exception {
        UUID customerId = UUID.randomUUID();
        MockHttpServletRequest request = requestWithToken(token(customerId, "CUSTOMER"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<Authentication> authentication = new AtomicReference<>();

        filter.doFilter(request, response, (servletRequest, servletResponse) ->
                authentication.set(SecurityContextHolder.getContext().getAuthentication()));

        assertEquals(customerId.toString(), authentication.get().getName());
        assertTrue(authentication.get().getAuthorities().stream()
                .anyMatch(authority -> authority.getAuthority().equals("ROLE_CUSTOMER")));
        assertEquals(200, response.getStatus());
    }

    @Test
    void malformedJwtReturnsConsistentUnauthorizedResponse() throws Exception {
        MockHttpServletRequest request = requestWithToken("not-a-jwt");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<Boolean> chainInvoked = new AtomicReference<>(false);

        filter.doFilter(request, response, (servletRequest, servletResponse) -> chainInvoked.set(true));

        assertEquals(401, response.getStatus());
        assertFalse(chainInvoked.get());
        assertTrue(response.getContentAsString().contains("\"message\""));
        assertTrue(response.getContentAsString().contains("token is invalid"));
    }

    @Test
    void jwtWithUnknownRoleIsRejected() throws Exception {
        MockHttpServletRequest request = requestWithToken(token(UUID.randomUUID(), "SUPERUSER"));
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (servletRequest, servletResponse) -> {
            throw new AssertionError("Invalid token must not continue through the filter chain");
        });

        assertEquals(401, response.getStatus());
    }

    @Test
    void missingBearerTokenContinuesAsAnonymous() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<Boolean> chainInvoked = new AtomicReference<>(false);

        filter.doFilter(request, response, (servletRequest, servletResponse) -> chainInvoked.set(true));

        assertTrue(chainInvoked.get());
        assertEquals(200, response.getStatus());
    }

    private MockHttpServletRequest requestWithToken(String token) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        return request;
    }

    private String token(UUID subject, String role) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(subject.toString())
                .claim("role", role)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(60)))
                .signWith(KEY)
                .compact();
    }
}
