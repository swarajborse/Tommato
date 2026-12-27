package com.tomato.security.ratelimit;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Resolves client IP addresses safely without blindly trusting X-Forwarded-For.
 * When behind a trusted reverse proxy chain, selects the entry at trustedProxyHops
 * from the right so client-prepended entries cannot spoof the rate-limit key.
 */
@Component
public class ClientIpResolver {

    private static final int MAX_IP_LENGTH = 45;
    private static final Pattern SAFE_IPV4_LITERAL = Pattern.compile(
            "^(\\d{1,3}\\.){3}\\d{1,3}$"
    );
    private static final Pattern SAFE_IPV6_LITERAL = Pattern.compile(
            "^[0-9a-fA-F:]+$"
    );

    private final RateLimitProperties properties;

    public ClientIpResolver(RateLimitProperties properties) {
        this.properties = properties;
    }

    public String resolve(HttpServletRequest request) {
        String remoteAddr = normalizeIp(request.getRemoteAddr());
        if (!properties.trustForwardedHeaders()) {
            return remoteAddr != null ? remoteAddr : "unknown";
        }

        String xForwardedFor = request.getHeader("X-Forwarded-For");
        if (!StringUtils.hasText(xForwardedFor)) {
            return remoteAddr != null ? remoteAddr : "unknown";
        }

        String[] rawParts = xForwardedFor.split(",");
        List<String> trimmed = new ArrayList<>(rawParts.length);
        for (String part : rawParts) {
            if (StringUtils.hasText(part)) {
                trimmed.add(part.trim());
            }
        }
        if (trimmed.isEmpty()) {
            return remoteAddr != null ? remoteAddr : "unknown";
        }

        int hops = Math.max(1, properties.trustedProxyHops());
        int targetIndex = trimmed.size() - hops;
        if (targetIndex < 0) {
            targetIndex = 0;
        }
        String candidate = normalizeIp(trimmed.get(targetIndex));
        if (candidate != null) {
            return candidate;
        }
        return remoteAddr != null ? remoteAddr : "unknown";
    }

    private String normalizeIp(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String value = raw.trim();
        if (value.length() > MAX_IP_LENGTH) {
            return null;
        }
        if (value.startsWith("[") && value.endsWith("]") && value.length() > 2) {
            value = value.substring(1, value.length() - 1);
        }
        int zoneIdx = value.indexOf('%');
        if (zoneIdx >= 0) {
            value = value.substring(0, zoneIdx);
        }
        boolean looksLikeIp = SAFE_IPV4_LITERAL.matcher(value).matches()
                || (value.contains(":") && SAFE_IPV6_LITERAL.matcher(value).matches());
        if (!looksLikeIp) {
            return null;
        }
        try {
            return InetAddress.getByName(value).getHostAddress();
        } catch (UnknownHostException ex) {
            return null;
        }
    }
}
