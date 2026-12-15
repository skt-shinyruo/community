package com.nowcoder.community.user.application;

import com.nowcoder.community.common.exception.BusinessException;
import com.nowcoder.community.user.api.model.UserProfileView;
import com.nowcoder.community.user.api.model.UserSummaryView;
import com.nowcoder.community.user.domain.model.UserProfile;
import com.nowcoder.community.user.domain.model.UserSummary;
import com.nowcoder.community.user.domain.repository.UserRepository;
import com.nowcoder.community.user.domain.service.UserReadDomainService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.nowcoder.community.common.exception.CommonErrorCode.INVALID_ARGUMENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserReadApplicationServiceTest {

    @Mock
    private UserRepository userRepository;

    @Test
    void getProfileShouldProjectOnlyUserOwnedState() {
        UserReadApplicationService service = new UserReadApplicationService(
                userRepository,
                new UserReadDomainService()
        );
        UUID userId = uuid(7);
        Date createTime = new Date();
        when(userRepository.findProfileById(userId))
                .thenReturn(Optional.of(new UserProfile(userId, "alice", "h7", 2, 1, createTime)));
        UserProfileView profile = service.getProfile(userId);

        assertThat(profile).extracting(
                UserProfileView::userId,
                UserProfileView::username,
                UserProfileView::headerUrl,
                UserProfileView::type,
                UserProfileView::status,
                UserProfileView::createTime
        ).containsExactly(userId, "alice", "h7", 2, 1, createTime);
        assertThat(Arrays.stream(UserProfileView.class.getRecordComponents())
                .map(component -> component.getName()))
                .doesNotContain("walletBalance", "walletStatus");
    }

    @Test
    void listSummariesByIdsShouldDeduplicateCapAndPreserveOrder() {
        UserReadApplicationService service = new UserReadApplicationService(
                userRepository,
                new UserReadDomainService()
        );
        UUID aliceId = uuid(7);
        UUID bobId = uuid(9);
        UUID tailId = uuid(11);
        List<UUID> raw = Arrays.asList(aliceId, bobId, aliceId, null, tailId);
        when(userRepository.listSummariesByIds(List.of(aliceId, bobId, tailId)))
                .thenReturn(List.of(
                        new UserSummary(aliceId, "alice", "h7", 1),
                        new UserSummary(bobId, "bob", "h9", 2),
                        new UserSummary(tailId, "tail", "h11", 3)
                ));

        List<UserSummaryView> result = service.listSummariesByIds(raw);

        assertThat(result).extracting(UserSummaryView::id).containsExactly(aliceId, bobId, tailId);
        assertThat(result).extracting(UserSummaryView::username).containsExactly("alice", "bob", "tail");
        verify(userRepository).listSummariesByIds(List.of(aliceId, bobId, tailId));
    }

    @Test
    void requireExistingUserShouldUseLightweightLookup() {
        UserReadApplicationService service = new UserReadApplicationService(
                userRepository,
                new UserReadDomainService()
        );
        UUID userId = uuid(7);
        when(userRepository.findSummaryById(userId))
                .thenReturn(Optional.of(new UserSummary(userId, "alice", "h7", 1)));

        service.requireExistingUser(userId);

        verify(userRepository).findSummaryById(userId);
        verify(userRepository, never()).findById(userId);
        verify(userRepository, never()).findProfileById(userId);
    }

    @Test
    void summaryLookupsShouldUseSummaryProjectionQueries() {
        UserReadApplicationService service = new UserReadApplicationService(
                userRepository,
                new UserReadDomainService()
        );
        UUID userId = uuid(7);
        when(userRepository.findSummaryById(userId))
                .thenReturn(Optional.of(new UserSummary(userId, "alice", "h7", 1)));
        when(userRepository.findSummaryByUsername("alice"))
                .thenReturn(Optional.of(new UserSummary(userId, "alice", "h7", 1)));
        when(userRepository.findSummaryByEmail("alice@example.com"))
                .thenReturn(Optional.of(new UserSummary(userId, "alice", "h7", 1)));

        assertThat(service.getSummaryById(userId).id()).isEqualTo(userId);
        assertThat(service.getSummaryByUsername(" alice ").id()).isEqualTo(userId);
        assertThat(service.findSummaryByEmailOrNull(" alice@example.com ").id()).isEqualTo(userId);

        verify(userRepository).findSummaryById(userId);
        verify(userRepository).findSummaryByUsername("alice");
        verify(userRepository).findSummaryByEmail("alice@example.com");
        verify(userRepository, never()).findById(userId);
        verify(userRepository, never()).findByUsername("alice");
        verify(userRepository, never()).findByEmail("alice@example.com");
    }

    @Test
    void getSummaryByIdShouldRejectNullUserId() {
        UserReadApplicationService service = new UserReadApplicationService(
                userRepository,
                new UserReadDomainService()
        );

        assertThatThrownBy(() -> service.getSummaryById(null))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException businessException = (BusinessException) ex;
                    assertThat(businessException.getErrorCode()).isEqualTo(INVALID_ARGUMENT);
                    assertThat(businessException.getMessage()).isEqualTo("userId 非法");
                });
    }

    private static UUID uuid(long suffix) {
        return UUID.fromString("00000000-0000-7000-8000-" + String.format("%012x", suffix));
    }
}
