package com.payshield;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
class SecurityConfig {
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    SecretKey jwtKey(@Value("${app.jwt-secret}") String secret) {
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    @Bean
    JwtFilter jwtFilter(SecretKey key, ObjectMapper objectMapper) {
        return new JwtFilter(key, objectMapper);
    }

    @Bean
    SecurityFilterChain filterChain(
            HttpSecurity http,
            JwtFilter filter,
            ObjectMapper objectMapper,
            @Value("${app.cors-allowed-origin}") String origin) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())
                .cors(cors -> cors.configurationSource(request -> {
                    var configuration = new org.springframework.web.cors.CorsConfiguration();
                    configuration.setAllowedOrigins(List.of(origin));
                    configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "OPTIONS"));
                    configuration.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key"));
                    return configuration;
                }))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) ->
                                SecurityErrorResponses.write(
                                        objectMapper,
                                        response,
                                        HttpStatus.UNAUTHORIZED,
                                        "Authentication is required or the token is invalid"))
                        .accessDeniedHandler((request, response, exception) ->
                                SecurityErrorResponses.write(
                                        objectMapper,
                                        response,
                                        HttpStatus.FORBIDDEN,
                                        "You do not have permission to access this resource")))
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers(
                                "/api/auth/**",
                                "/v3/api-docs/**",
                                "/swagger-ui/**",
                                "/actuator/health",
                                "/error")
                        .permitAll()
                        .requestMatchers("/api/admin/**").hasRole(Role.ADMIN.name())
                        .anyRequest()
                        .authenticated())
                .addFilterBefore(filter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }
}

class JwtFilter extends OncePerRequestFilter {
    private final SecretKey key;
    private final ObjectMapper objectMapper;

    JwtFilter(SecretKey key, ObjectMapper objectMapper) {
        this.key = key;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        String authorization = request.getHeader("Authorization");
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            chain.doFilter(request, response);
            return;
        }

        try {
            var claims = Jwts.parser()
                    .verifyWith(key)
                    .build()
                    .parseSignedClaims(authorization.substring("Bearer ".length()))
                    .getPayload();

            String subject = claims.getSubject();
            if (subject == null || subject.isBlank()) {
                throw new IllegalArgumentException("JWT subject is missing");
            }
            UUID customerId = UUID.fromString(subject);
            String roleClaim = claims.get("role", String.class);
            if (roleClaim == null || roleClaim.isBlank()) {
                throw new IllegalArgumentException("JWT role is missing");
            }
            Role role = Role.valueOf(roleClaim);

            var authentication = new UsernamePasswordAuthenticationToken(
                    customerId.toString(),
                    null,
                    List.of(new SimpleGrantedAuthority("ROLE_" + role.name())));
            org.springframework.security.core.context.SecurityContextHolder.getContext()
                    .setAuthentication(authentication);
        } catch (JwtException | IllegalArgumentException exception) {
            SecurityErrorResponses.write(
                    objectMapper,
                    response,
                    HttpStatus.UNAUTHORIZED,
                    "Authentication is required or the token is invalid");
            return;
        }

        chain.doFilter(request, response);
    }
}

final class SecurityErrorResponses {
    private SecurityErrorResponses() {}

    static void write(
            ObjectMapper objectMapper,
            HttpServletResponse response,
            HttpStatus status,
            String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(
                response.getOutputStream(),
                new ApiError(Instant.now(), status.value(), status.getReasonPhrase(), message, null));
    }
}
