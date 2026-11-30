package com.fitmatch.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.util.List;

/** Cookie refresh/logout require a non-simple request and a trusted Origin. */
@Component
@RequiredArgsConstructor
public class SessionRequestFilter extends OncePerRequestFilter {
    private final RestAccessDeniedHandler denied;
    @Value("${cors.allowed-origins:*}") private List<String> origins;
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        if ("POST".equals(request.getMethod()) && path.startsWith("/api/auth/")) {
            String origin = request.getHeader("Origin");
            String self = request.getScheme() + "://" + request.getHeader("Host");
            boolean originAllowed = origin == null || origins.contains(origin) || origin.equals(self);
            boolean cookieEndpoint = path.equals("/api/auth/refresh") || path.equals("/api/auth/logout");
            if (!originAllowed || cookieEndpoint && !"1".equals(request.getHeader("X-FitMatch-Request"))) {
                denied.handle(request, response, new AccessDeniedException("Untrusted session request"));
                return;
            }
        }
        chain.doFilter(request,response);
    }
}
