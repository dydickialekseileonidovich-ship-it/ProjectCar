package com.example.fleet.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;

@Configuration
public class FleetSecurity {
    @Bean
    UserDetailsService accounts(@Value("${fleet.admin.password:1}") String password,
                                @Value("${fleet.mechanic.password:2}") String mechanicPassword) {
        var encoder = new BCryptPasswordEncoder();
        return new InMemoryUserDetailsManager(
                User.withUsername("администратор").password("{bcrypt}" + encoder.encode(password)).roles("ADMIN").build(),
                User.withUsername("механик").password("{bcrypt}" + encoder.encode(mechanicPassword)).roles("MECHANIC").build());
    }

    @Bean
    SecurityFilterChain access(HttpSecurity http) throws Exception {
        return http.authorizeHttpRequests(auth -> auth
                        .requestMatchers("/login.html", "/auth/csrf").permitAll()
                        .requestMatchers("/mechanic.html", "/api/mechanic/**").hasRole("MECHANIC")
                        .anyRequest().hasRole("ADMIN"))
                .exceptionHandling(errors -> errors.defaultAuthenticationEntryPointFor(
                        new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED), new AntPathRequestMatcher("/api/**")))
                .formLogin(form -> form.loginPage("/login.html").loginProcessingUrl("/login")
                        .successHandler((request, response, auth) -> {
                            boolean mechanic = auth.getAuthorities().stream()
                                    .anyMatch(a -> a.getAuthority().equals("ROLE_MECHANIC"));
                            response.sendRedirect(mechanic ? "/mechanic.html" : "/");
                        }).failureUrl("/login.html?error").permitAll())
                .logout(logout -> logout.logoutSuccessUrl("/login.html").deleteCookies("JSESSIONID"))
                .build();
    }
}
