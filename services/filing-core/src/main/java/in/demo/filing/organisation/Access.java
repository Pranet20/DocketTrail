package in.demo.filing.organisation;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.*;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import java.security.Principal;
import java.util.Map;

@Configuration
class Access {
    @Bean
    SecurityFilterChain chain(HttpSecurity http, ObjectProvider<ClientRegistrationRepository> clients) throws Exception {
        if (clients.getIfAvailable() != null) {
            http.oauth2Login(login -> login.defaultSuccessUrl("/", true).failureUrl("/?login=failed"));
        }
        return http.authorizeHttpRequests(rules -> rules
                .requestMatchers("/actuator/prometheus").permitAll()
                .requestMatchers("/v1/system/status", "/v1/system/ready", "/v1/internal/receipts/*").permitAll()
                .anyRequest().authenticated())
            .exceptionHandling(errors -> errors.authenticationEntryPoint((req, res, ex) -> res.setStatus(401)))
            .logout(logout -> logout.logoutSuccessHandler((req, res, auth) -> res.setStatus(204)))
            .build();
    }
}

@RestController
class Account {
    @GetMapping("/v1/me")
    Map<String, String> me(Principal user, CsrfToken csrf) {
        return Map.of("id", user.getName(), "csrf", csrf.getToken());
    }
}
