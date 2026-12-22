package com.tomato.security.filter;

import com.tomato.security.authentication.CustomUserDetailsService;
import com.tomato.security.authentication.UserPrincipal;
import com.tomato.security.jwt.JwtClaims;
import com.tomato.security.jwt.JwtService;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    public static final String AUTH_ERROR_ATTRIBUTE = "tomato.auth.error";
    private static final String BEARER_PREFIX = "Bearer ";
    private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationFilter.class);

    private final JwtService jwtService;
    private final CustomUserDetailsService userDetailsService;

    public JwtAuthenticationFilter(JwtService jwtService, CustomUserDetailsService userDetailsService) {
        this.jwtService = jwtService;
        this.userDetailsService = userDetailsService;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (!StringUtils.hasText(authHeader) || !authHeader.startsWith(BEARER_PREFIX)) {
            filterChain.doFilter(request, response);
            return;
        }

        String token = authHeader.substring(BEARER_PREFIX.length()).trim();
        if (!StringUtils.hasText(token)) {
            request.setAttribute(AUTH_ERROR_ATTRIBUTE, "Missing authentication token");
            SecurityContextHolder.clearContext();
            filterChain.doFilter(request, response);
            return;
        }

        try {
            JwtClaims claims = jwtService.parseAndValidate(token);
            UserPrincipal principal = userDetailsService.loadUserById(claims.userId());

            if (!principal.isEnabled()) {
                log.debug("Rejected JWT for inactive userId={}", claims.userId());
                request.setAttribute(AUTH_ERROR_ATTRIBUTE, "User account is inactive");
                SecurityContextHolder.clearContext();
                filterChain.doFilter(request, response);
                return;
            }

            if (principal.getRole() != claims.role() || !principal.getEmail().equalsIgnoreCase(claims.email())) {
                log.debug("Rejected JWT with stale identity claims for userId={}", claims.userId());
                request.setAttribute(AUTH_ERROR_ATTRIBUTE, "Authentication token is no longer valid");
                SecurityContextHolder.clearContext();
                filterChain.doFilter(request, response);
                return;
            }

            UsernamePasswordAuthenticationToken authentication =
                    new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
            authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
            SecurityContextHolder.getContext().setAuthentication(authentication);
        } catch (ExpiredJwtException ex) {
            log.debug("Rejected expired JWT on path={}", request.getRequestURI());
            request.setAttribute(AUTH_ERROR_ATTRIBUTE, "Authentication token has expired");
            SecurityContextHolder.clearContext();
        } catch (JwtException | UsernameNotFoundException | IllegalArgumentException ex) {
            log.debug("Rejected invalid JWT on path={}: {}", request.getRequestURI(), ex.getClass().getSimpleName());
            request.setAttribute(AUTH_ERROR_ATTRIBUTE, "Invalid authentication token");
            SecurityContextHolder.clearContext();
        }

        filterChain.doFilter(request, response);
    }
}
