package io.github.datagenplorix.commonbase.system.security;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Resolves the client IP once per request and exposes it as a request
 * attribute. This lets modules that build audit context through
 * {@code AuditContext.from(authentication, request)} share the same
 * trusted-proxy-aware IP resolution without duplicating the resolver.
 */
@Component
public class ClientIpFilter extends OncePerRequestFilter {

    private final ClientIpResolver clientIpResolver;

    public ClientIpFilter(ClientIpResolver clientIpResolver) {
        this.clientIpResolver = clientIpResolver;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String clientIp = clientIpResolver.resolve(request);
        if (clientIp != null) {
            request.setAttribute(ClientIpResolver.REQUEST_ATTRIBUTE, clientIp);
        }
        filterChain.doFilter(request, response);
    }
}
