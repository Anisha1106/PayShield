package com.payshield;

import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;

@Configuration
@SecurityScheme(
        name = "bearerAuth",
        type = SecuritySchemeType.HTTP,
        scheme = "bearer",
        bearerFormat = "JWT")
class OpenApiConfig {
    @Bean
    OpenAPI payShieldOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("PayShield API")
                        .version("1.0")
                        .description("""
                                Educational local payment simulation. No real card data or payment gateway is used.
                                Protected endpoints require a JWT Bearer token. Payment requests require an
                                Idempotency-Key; a retry with a changed payload receives HTTP 409.
                                """));
    }
}
