package com.payshield;

import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.util.Locale;

@Configuration class Bootstrap {
    @Bean CommandLineRunner seedAdmin(CustomerRepository customers,PasswordEncoder encoder){return args->{String email=System.getenv("ADMIN_EMAIL"),password=System.getenv("ADMIN_PASSWORD");if(email!=null&&!email.isBlank()&&password!=null&&password.length()>=12){email=email.toLowerCase(Locale.ROOT);if(customers.findByEmail(email).isEmpty())customers.save(new Customer(email,encoder.encode(password),"PayShield Administrator",Role.ADMIN));}};}
}
