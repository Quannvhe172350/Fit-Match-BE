package com.fitmatch.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;
import java.time.Duration;

@Component
public class SessionCookies {
    @Value("${app.security.secure-cookies:true}") private boolean secure;
    @Value("${jwt.refresh-token-expiration:604800000}") private long ttlMillis;
    private String name() { return secure ? "__Host-fitmatch.refresh" : "fitmatch.refresh"; }
    public String read(HttpServletRequest request) {
        if (request.getCookies() != null) for (var cookie : request.getCookies()) {
            if (name().equals(cookie.getName())) return cookie.getValue();
        }
        return null;
    }
    public String issue(String token) { return cookie(token, Duration.ofMillis(ttlMillis)); }
    public String clear() { return cookie("", Duration.ZERO); }
    private String cookie(String token, Duration maxAge) {
        return ResponseCookie.from(name(), token).httpOnly(true).secure(secure)
                .path("/").sameSite("Strict").maxAge(maxAge).build().toString();
    }
}
