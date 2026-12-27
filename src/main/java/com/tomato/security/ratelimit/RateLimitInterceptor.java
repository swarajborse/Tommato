package com.tomato.security.ratelimit;

import com.tomato.common.exception.TooManyRequestsException;
import com.tomato.eval.config.EvalProperties;
import com.tomato.security.authentication.UserPrincipal;
import com.tomato.support.config.SupportAiProperties;
import com.tomato.support.security.SupportRateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

@Component
public class RateLimitInterceptor implements HandlerInterceptor {

    public static final String HEADER_LIMIT = "X-RateLimit-Limit";
    public static final String HEADER_REMAINING = "X-RateLimit-Remaining";
    public static final String HEADER_RETRY_AFTER = "Retry-After";

    private final RateLimiter rateLimiter;
    private final RateLimitProperties properties;
    private final ClientIpResolver clientIpResolver;
    private final SupportAiProperties supportAiProperties;
    private final SupportRateLimiter supportRateLimiterFallback;
    private final EvalProperties evalProperties;

    public RateLimitInterceptor(
            RateLimiter rateLimiter,
            RateLimitProperties properties,
            ClientIpResolver clientIpResolver,
            SupportAiProperties supportAiProperties,
            SupportRateLimiter supportRateLimiterFallback,
            EvalProperties evalProperties
    ) {
        this.rateLimiter = rateLimiter;
        this.properties = properties;
        this.clientIpResolver = clientIpResolver;
        this.supportAiProperties = supportAiProperties;
        this.supportRateLimiterFallback = supportRateLimiterFallback;
        this.evalProperties = evalProperties;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!properties.enabled() || !"POST".equalsIgnoreCase(request.getMethod())) {
            return true;
        }

        String pattern = resolveBestPattern(request);
        if (pattern == null) {
            return true;
        }

        MatchedPolicy matched = matchPolicy(pattern, request);
        if (matched == null) {
            return true;
        }

        RateLimitDecision decision = rateLimiter.checkAndConsume(matched.policy(), matched.scopeKey());
        if (decision.degradedFailOpen()) {
            // Preserve local per-user protection on AI support even during a transient Redis outage.
            if ("support_ask".equals(matched.policy().bucket()) && matched.userPrincipal() != null) {
                supportRateLimiterFallback.checkAllowed(matched.userPrincipal().getId());
            }
            return true;
        }

        response.setHeader(HEADER_LIMIT, Integer.toString(decision.limit()));
        response.setHeader(HEADER_REMAINING, Long.toString(decision.remaining()));

        if (!decision.allowed()) {
            response.setHeader(HEADER_RETRY_AFTER, Long.toString(decision.retryAfterSeconds()));
            throw new TooManyRequestsException(
                    "Rate limit exceeded for " + matched.displayName() + ". Please retry after "
                            + decision.retryAfterSeconds() + " seconds.",
                    decision.retryAfterSeconds(),
                    decision.limit(),
                    0L
            );
        }
        return true;
    }

    private MatchedPolicy matchPolicy(String pattern, HttpServletRequest request) {
        return switch (pattern) {
            case "/api/auth/login" -> new MatchedPolicy(
                    new RateLimitPolicy("auth_login", properties.authLogin().limit(), properties.authLogin().windowSeconds()),
                    "ip:" + clientIpResolver.resolve(request),
                    "login",
                    null
            );
            case "/api/auth/register" -> new MatchedPolicy(
                    new RateLimitPolicy("auth_register", properties.authRegister().limit(), properties.authRegister().windowSeconds()),
                    "ip:" + clientIpResolver.resolve(request),
                    "registration",
                    null
            );
            case "/api/payments/webhook" -> new MatchedPolicy(
                    new RateLimitPolicy("payment_webhook", properties.paymentWebhook().limit(), properties.paymentWebhook().windowSeconds()),
                    "ip:" + clientIpResolver.resolve(request),
                    "payment webhook",
                    null
            );
            case "/api/eval/actors" -> {
                // Preserve exact HTTP 404 behavior when EVAL_ENABLED=false.
                if (!evalProperties.enabled()) {
                    yield null;
                }
                yield new MatchedPolicy(
                        new RateLimitPolicy("eval_actors", properties.evalActors().limit(), properties.evalActors().windowSeconds()),
                        "ip:" + clientIpResolver.resolve(request),
                        "evaluation actors",
                        null
                );
            }
            case "/api/orders" -> {
                UserPrincipal principal = currentPrincipal();
                if (principal == null) {
                    yield null;
                }
                yield new MatchedPolicy(
                        new RateLimitPolicy("orders_create", properties.ordersCreate().limit(), properties.ordersCreate().windowSeconds()),
                        "user:" + principal.getId(),
                        "order creation",
                        principal
                );
            }
            case "/api/riders/{id}/location" -> {
                UserPrincipal principal = currentPrincipal();
                if (principal == null) {
                    yield null;
                }
                yield new MatchedPolicy(
                        new RateLimitPolicy("rider_location", properties.riderLocation().limit(), properties.riderLocation().windowSeconds()),
                        "user:" + principal.getId(),
                        "rider location updates",
                        principal
                );
            }
            case "/api/support/ask" -> {
                UserPrincipal principal = currentPrincipal();
                if (principal == null) {
                    yield null;
                }
                int limit = properties.supportAsk().limit() > 0
                        ? properties.supportAsk().limit()
                        : supportAiProperties.rateLimitPerMinute();
                yield new MatchedPolicy(
                        new RateLimitPolicy("support_ask", limit, properties.supportAsk().windowSeconds()),
                        "user:" + principal.getId(),
                        "support requests",
                        principal
                );
            }
            default -> null;
        };
    }

    private String resolveBestPattern(HttpServletRequest request) {
        Object attr = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (attr instanceof String str && !str.isBlank()) {
            return str;
        }
        return null;
    }

    private UserPrincipal currentPrincipal() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UserPrincipal principal) {
            return principal;
        }
        return null;
    }

    private record MatchedPolicy(
            RateLimitPolicy policy,
            String scopeKey,
            String displayName,
            UserPrincipal userPrincipal
    ) {
    }
}
