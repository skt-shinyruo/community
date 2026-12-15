package com.nowcoder.community.auth.application;

import com.nowcoder.community.app.CommunityAppApplication;
import com.nowcoder.community.auth.application.TokenFreshnessApplicationService.TokenFreshnessResult;
import com.nowcoder.community.common.id.BinaryUuidCodec;
import com.nowcoder.community.user.api.action.UserCredentialActionApi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        classes = CommunityAppApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.MOCK
)
@ActiveProfiles("test")
class TokenFreshnessApplicationServiceIntegrationTest {

    private static final UUID USER_ID = UUID.fromString("00000000-0000-7000-8000-000000000223");

    @Autowired
    private TokenFreshnessApplicationService tokenFreshnessApplicationService;

    @Autowired
    private UserCredentialActionApi userCredentialActionApi;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        cleanup();
    }

    @AfterEach
    void tearDown() {
        cleanup();
    }

    @Test
    void verifyShouldAcceptFreshActiveToken() {
        insertUser(1, null, 7L);

        assertThat(tokenFreshnessApplicationService.verify(USER_ID, 7L).status())
                .isEqualTo(TokenFreshnessResult.Status.ACCEPTED);
    }

    @Test
    void verifyShouldDenyActivelyBannedAccount() {
        insertUser(1, Instant.now().plusSeconds(3600), 7L);

        assertThat(tokenFreshnessApplicationService.verify(USER_ID, 7L).status())
                .isEqualTo(TokenFreshnessResult.Status.DENIED);
    }

    @Test
    void verifyShouldAcceptAccountWhoseBanHasExpired() {
        insertUser(1, Instant.now().minusSeconds(3600), 7L);

        assertThat(tokenFreshnessApplicationService.verify(USER_ID, 7L).status())
                .isEqualTo(TokenFreshnessResult.Status.ACCEPTED);
    }

    @Test
    void verifyShouldRejectTokenAfterSecurityVersionChanges() {
        insertUser(1, null, 8L);

        assertThat(tokenFreshnessApplicationService.verify(USER_ID, 7L).status())
                .isEqualTo(TokenFreshnessResult.Status.STALE);
    }

    @Test
    void verifyShouldRejectOldTokenImmediatelyAfterPasswordChange() {
        insertUser(1, null, 7L);

        assertThat(userCredentialActionApi.updatePasswordIfSecurityVersion(USER_ID, "newpass12", 7L)).isTrue();

        long currentSecurityVersion = jdbcTemplate.queryForObject(
                "select security_version from user where id = ?",
                Long.class,
                BinaryUuidCodec.toBytes(USER_ID)
        );
        assertThat(tokenFreshnessApplicationService.verify(USER_ID, 7L).status())
                .isEqualTo(TokenFreshnessResult.Status.STALE);
        assertThat(tokenFreshnessApplicationService.verify(USER_ID, currentSecurityVersion).status())
                .isEqualTo(TokenFreshnessResult.Status.ACCEPTED);
    }

    private void cleanup() {
        jdbcTemplate.update("delete from auth_refresh_token where user_id = ?", BinaryUuidCodec.toBytes(USER_ID));
        jdbcTemplate.update("delete from user where id = ?", BinaryUuidCodec.toBytes(USER_ID));
    }

    private void insertUser(int status, Instant banUntil, long securityVersion) {
        jdbcTemplate.update(
                """
                        insert into user(
                            id, username, password, salt, email, type, status, header_url,
                            create_time, mute_until, ban_until, policy_version, security_version
                        ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                BinaryUuidCodec.toBytes(USER_ID),
                "freshness-user-223",
                "encoded-password",
                "salt",
                "freshness-223@example.com",
                0,
                status,
                "header",
                Timestamp.from(Instant.parse("2026-08-01T00:00:00Z")),
                null,
                banUntil == null ? null : Timestamp.from(banUntil),
                0L,
                securityVersion
        );
    }
}
