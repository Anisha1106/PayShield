package com.payshield;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;
import javax.crypto.SecretKey;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Configuration
class SecurityConfig {
    @Bean PasswordEncoder passwordEncoder(){return new BCryptPasswordEncoder();}
    @Bean SecretKey jwtKey(@Value("${app.jwt-secret}") String secret){return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));}
    @Bean JwtFilter jwtFilter(SecretKey key){return new JwtFilter(key);}
    @Bean SecurityFilterChain filterChain(HttpSecurity http,JwtFilter filter,@Value("${app.cors-allowed-origin}") String origin) throws Exception {
        return http.csrf(c->c.disable()).cors(c->c.configurationSource(req->{var cfg=new org.springframework.web.cors.CorsConfiguration();cfg.setAllowedOrigins(List.of(origin));cfg.setAllowedMethods(List.of("GET","POST","PUT","PATCH","OPTIONS"));cfg.setAllowedHeaders(List.of("Authorization","Content-Type","Idempotency-Key"));return cfg;})).sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.STATELESS)).authorizeHttpRequests(a->a.requestMatchers("/api/auth/**","/v3/api-docs/**","/swagger-ui/**","/actuator/health","/error").permitAll().requestMatchers("/api/admin/**").hasRole("ADMIN").anyRequest().authenticated()).addFilterBefore(filter,UsernamePasswordAuthenticationFilter.class).build();
    }
}
class JwtFilter extends OncePerRequestFilter {
    private final SecretKey key; JwtFilter(SecretKey key){this.key=key;}
    @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain)throws ServletException,IOException {
        String h=req.getHeader("Authorization"); if(h!=null&&h.startsWith("Bearer "))try{var c=Jwts.parser().verifyWith(key).build().parseSignedClaims(h.substring(7)).getPayload();String id=c.getSubject(),role=c.get("role",String.class);var auth=new UsernamePasswordAuthenticationToken(id,null,List.of(new SimpleGrantedAuthority("ROLE_"+role)));org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(auth);}catch(Exception ignored){}
        chain.doFilter(req,res);
    }
}
