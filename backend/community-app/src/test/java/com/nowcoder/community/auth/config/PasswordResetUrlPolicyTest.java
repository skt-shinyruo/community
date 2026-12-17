package com.nowcoder.community.auth.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PasswordResetUrlPolicyTest {

    @Test
    void normalizeShouldKeepAValidHttpsPathAndRemoveTrailingSlash() {
        assertThat(PasswordResetUrlPolicy.normalizeHttpsBaseUrl(
                " https://community.example/account/ "
        )).isEqualTo("https://community.example/account");
    }

    @Test
    void normalizeShouldAcceptValidExplicitPortBoundaries() {
        for (int port : new int[]{1, 8443, 65_535}) {
            assertThat(PasswordResetUrlPolicy.normalizeHttpsBaseUrl(
                    "https://community.example:" + port + "/reset"
            )).isEqualTo("https://community.example:" + port + "/reset");
        }
    }

    @Test
    void normalizeShouldRejectEmptyOutOfRangeOrZeroPort() {
        for (String value : new String[]{
                "https://community.example:/reset",
                "https://community.example:0",
                "https://community.example:65536"
        }) {
            assertThatThrownBy(() -> PasswordResetUrlPolicy.normalizeHttpsBaseUrl(value))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void normalizeBaseUrlShouldAllowHttpForLoopbackDevelopmentHosts() {
        assertThat(PasswordResetUrlPolicy.normalizeBaseUrl("http://localhost:12881/"))
                .isEqualTo("http://localhost:12881");
        assertThat(PasswordResetUrlPolicy.normalizeBaseUrl("http://127.0.0.1:12881"))
                .isEqualTo("http://127.0.0.1:12881");
        assertThat(PasswordResetUrlPolicy.normalizeBaseUrl("http://[::1]:12881"))
                .isEqualTo("http://[::1]:12881");
    }

    @Test
    void normalizeBaseUrlShouldRejectNonLoopbackHttpAndLoopbackLookalikes() {
        for (String value : new String[]{
                "http://community.example",
                "http://localhost.evil.example",
                "http://127.0.0.1.evil.example",
                "http://localhost:0",
                "http://user@localhost:12881",
                "http://localhost:12881?next=https://evil.example",
                "http://localhost:12881#fragment"
        }) {
            assertThatThrownBy(() -> PasswordResetUrlPolicy.normalizeBaseUrl(value))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void normalizeHttpsBaseUrlShouldStillRejectLoopbackHttpInProduction() {
        assertThatThrownBy(() -> PasswordResetUrlPolicy.normalizeHttpsBaseUrl("http://localhost:12881"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("password reset base URL must be an absolute HTTPS URL");
    }
}
