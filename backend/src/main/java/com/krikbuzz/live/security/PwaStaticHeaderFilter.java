package com.krikbuzz.live.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Ensures browsers always revalidate the service worker, HTML shell, and web
 * app manifest on new deploys so updated bundles replace old caches promptly.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class PwaStaticHeaderFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        if ("GET".equalsIgnoreCase(request.getMethod()) || "HEAD".equalsIgnoreCase(request.getMethod())) {
            String path = request.getRequestURI();
            if ("/sw.js".equals(path)) {
                response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache, no-store, must-revalidate");
                response.setHeader("Service-Worker-Allowed", "/");
            } else if ("/".equals(path) || "/index.html".equals(path)) {
                response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache, no-store, must-revalidate");
            } else if ("/manifest.webmanifest".equals(path)) {
                response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache");
            }
        }
        filterChain.doFilter(request, response);
    }
}
