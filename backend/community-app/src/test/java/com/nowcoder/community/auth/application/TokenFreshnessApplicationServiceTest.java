package com.nowcoder.community.auth.application;

import com.nowcoder.community.auth.application.TokenFreshnessApplicationService.TokenFreshnessResult;
import com.nowcoder.community.user.api.model.UserSecurityProjectionView;
import com.nowcoder.community.user.api.query.UserCredentialQueryApi;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class TokenFreshnessApplicationServiceTest {

    private final UserCredentialQueryApi userCredentialQueryApi = mock(UserCredentialQueryApi.class);
    private final TokenFreshnessApplicationService service = new TokenFreshnessApplicationService(userCredentialQueryApi);

    @Test
    void verifyShouldAcceptFreshActiveToken() {
        UUID userId = uuid(7);
        when(userCredentialQueryApi.getSecurityProjectionByUserId(userId))
                .thenReturn(new UserSecurityProjectionView(userId, 1, null, 123L, true));

        TokenFreshnessResult result = service.verify(userId, 123L);

        assertThat(result.status()).isEqualTo(TokenFreshnessResult.Status.ACCEPTED);
        verify(userCredentialQueryApi).getSecurityProjectionByUserId(userId);
        verifyNoMoreInteractions(userCredentialQueryApi);
    }

    @Test
    void verifyShouldDenyActivelyBannedAccount() {
        UUID userId = uuid(7);
        when(userCredentialQueryApi.getSecurityProjectionByUserId(userId))
                .thenReturn(new UserSecurityProjectionView(
                        userId,
                        1,
                        Instant.parse("2030-01-01T00:00:00Z"),
                        123L,
                        false
                ));

        TokenFreshnessResult result = service.verify(userId, 123L);

        assertThat(result.status()).isEqualTo(TokenFreshnessResult.Status.DENIED);
    }

    @Test
    void verifyShouldRejectStaleTokenWhenSecurityVersionChanges() {
        UUID userId = uuid(7);
        when(userCredentialQueryApi.getSecurityProjectionByUserId(userId))
                .thenReturn(new UserSecurityProjectionView(userId, 1, null, 124L, true));

        TokenFreshnessResult result = service.verify(userId, 123L);

        assertThat(result.status()).isEqualTo(TokenFreshnessResult.Status.STALE);
    }

    @Test
    void verifyShouldDenyDisabledAccount() {
        UUID userId = uuid(7);
        when(userCredentialQueryApi.getSecurityProjectionByUserId(userId))
                .thenReturn(new UserSecurityProjectionView(userId, 0, null, 123L, false));

        TokenFreshnessResult result = service.verify(userId, 123L);

        assertThat(result.status()).isEqualTo(TokenFreshnessResult.Status.DENIED);
    }

    @Test
    void verifyShouldDenyMissingAccount() {
        UUID userId = uuid(7);
        when(userCredentialQueryApi.getSecurityProjectionByUserId(userId)).thenReturn(null);

        TokenFreshnessResult result = service.verify(userId, 123L);

        assertThat(result.status()).isEqualTo(TokenFreshnessResult.Status.DENIED);
    }

    @Test
    void verifyShouldTreatMissingOrNonPositiveTokenVersionAsStale() {
        UUID userId = uuid(7);

        assertThat(service.verify(userId, 0L).status()).isEqualTo(TokenFreshnessResult.Status.STALE);
        assertThat(service.verify(null, 123L).status()).isEqualTo(TokenFreshnessResult.Status.STALE);
        verifyNoMoreInteractions(userCredentialQueryApi);
    }

    private static UUID uuid(long suffix) {
        return UUID.fromString("00000000-0000-7000-8000-" + String.format("%012x", suffix));
    }
}
