package com.rotacultural.rcservice.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

final class CatalogSyncTokenFilter extends OncePerRequestFilter {
    private static final String HEADER = "X-Catalog-Sync-Token";
    private final byte[] token;

    CatalogSyncTokenFilter(String configuredToken) {
        if (!configuredToken.isEmpty() && configuredToken.codePointCount(0, configuredToken.length()) < 32) {
            throw new IllegalArgumentException("CATALOG_SYNC_TOKEN precisa ter pelo menos 32 caracteres");
        }
        this.token = configuredToken.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !path.equals("/catalog/sync") && !path.startsWith("/catalog/sync/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String supplied = request.getHeader(HEADER);
        if (supplied != null) {
            if (token.length == 0 || !MessageDigest.isEqual(token, supplied.getBytes(StandardCharsets.UTF_8))) {
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    "catalog-sync", null, List.of(new SimpleGrantedAuthority("ROLE_CATALOG_SYNC"))));
            SecurityContextHolder.setContext(context);
        }
        chain.doFilter(request, response);
    }
}
