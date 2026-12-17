package com.nowcoder.community.auth.config;

import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

public final class PasswordResetUrlPolicy {

    private PasswordResetUrlPolicy() {
    }

    public static String normalizeBaseUrl(String value) {
        return normalize(value, true);
    }

    public static String normalizeHttpsBaseUrl(String value) {
        return normalize(value, false);
    }

    private static String normalize(String value, boolean allowLoopbackHttp) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException("password reset base URL is required");
        }

        URI uri;
        try {
            uri = new URI(value.trim());
        } catch (URISyntaxException exception) {
            throw new IllegalArgumentException("password reset base URL is invalid", exception);
        }
        int port = uri.getPort();
        String rawAuthority = uri.getRawAuthority();
        String scheme = uri.getScheme();
        boolean https = "https".equalsIgnoreCase(scheme);
        boolean loopbackHttp = allowLoopbackHttp
                && "http".equalsIgnoreCase(scheme)
                && isLoopbackHost(uri.getHost());
        if (!uri.isAbsolute()
                || uri.isOpaque()
                || !(https || loopbackHttp)
                || !StringUtils.hasText(uri.getHost())
                || (rawAuthority != null && rawAuthority.endsWith(":"))
                || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null
                || (port != -1 && (port < 1 || port > 65_535))) {
            throw new IllegalArgumentException(allowLoopbackHttp
                    ? "password reset base URL must be an absolute HTTPS or loopback HTTP URL"
                    : "password reset base URL must be an absolute HTTPS URL");
        }

        String normalized = uri.normalize().toASCIIString();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private static boolean isLoopbackHost(String host) {
        if (!StringUtils.hasText(host)) {
            return false;
        }
        String normalized = host.trim().toLowerCase(Locale.ROOT);
        return "localhost".equals(normalized)
                || "127.0.0.1".equals(normalized)
                || "::1".equals(normalized)
                || "[::1]".equals(normalized);
    }
}
