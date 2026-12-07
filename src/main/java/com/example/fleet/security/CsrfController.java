package com.example.fleet.security;

import java.util.Map;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CsrfController {
    @GetMapping("/auth/csrf")
    public Map<String, String> token(CsrfToken token) {
        return Map.of("token", token.getToken());
    }
}
