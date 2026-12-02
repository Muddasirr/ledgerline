package io.github.muddasirr.ledgerline.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Stateless OAuth2 resource server. Access is by JWT scope:
 * {@code ledger:read} for GETs, {@code ledger:write} to open accounts and transfer,
 * {@code ledger:admin} for deposits and operations endpoints.
 */
@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain api(HttpSecurity http) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/actuator/health/**", "/actuator/prometheus", "/actuator/info").permitAll()
                .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                .requestMatchers("/oauth2/jwks", "/dev/token").permitAll()
                .requestMatchers("/api/v1/deposits", "/api/v1/admin/**").hasAuthority("SCOPE_ledger:admin")
                .requestMatchers(HttpMethod.GET, "/api/**").hasAuthority("SCOPE_ledger:read")
                .requestMatchers("/api/**").hasAuthority("SCOPE_ledger:write")
                .anyRequest().denyAll())
            .oauth2ResourceServer(o -> o.jwt(Customizer.withDefaults()));
        return http.build();
    }
}
