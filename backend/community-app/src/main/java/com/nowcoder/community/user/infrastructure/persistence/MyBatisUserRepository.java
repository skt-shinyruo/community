package com.nowcoder.community.user.infrastructure.persistence;

import com.nowcoder.community.common.exception.BusinessException;
import com.nowcoder.community.common.exception.CommonErrorCode;
import com.nowcoder.community.user.domain.model.UserAccount;
import com.nowcoder.community.user.domain.model.UserModerationStatus;
import com.nowcoder.community.user.domain.model.UserProfile;
import com.nowcoder.community.user.domain.model.UserSecurityProjection;
import com.nowcoder.community.user.domain.model.UserSummary;
import com.nowcoder.community.user.domain.repository.UserRepository;
import com.nowcoder.community.user.infrastructure.persistence.dataobject.UserDataObject;
import com.nowcoder.community.user.infrastructure.persistence.mapper.UserMapper;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Repository
public class MyBatisUserRepository implements UserRepository {

    private static final int USER_POLICY_VERSION_COUNTER_ID = 1;
    private static final int USER_SECURITY_VERSION_COUNTER_ID = 1;

    private final UserMapper userMapper;

    public MyBatisUserRepository(UserMapper userMapper) {
        this.userMapper = Objects.requireNonNull(userMapper, "userMapper must not be null");
    }

    @Override
    public Optional<UserAccount> findById(UUID userId) {
        return Optional.ofNullable(toAccount(userMapper.selectById(userId)));
    }

    @Override
    public Optional<UserAccount> findByIdForUpdate(UUID userId) {
        return Optional.ofNullable(toAccount(userMapper.selectByIdForUpdate(userId)));
    }

    @Override
    public Optional<UserAccount> findByUsername(String username) {
        return Optional.ofNullable(toAccount(userMapper.selectByName(username)));
    }

    @Override
    public Optional<UserAccount> findByEmail(String email) {
        return Optional.ofNullable(toAccount(userMapper.selectByEmail(email)));
    }

    @Override
    public Optional<UserProfile> findProfileById(UUID userId) {
        return Optional.ofNullable(toProfile(userMapper.selectProfileById(userId)));
    }

    @Override
    public Optional<UserSummary> findSummaryById(UUID userId) {
        return Optional.ofNullable(toSummary(userMapper.selectSummaryById(userId)));
    }

    @Override
    public Optional<UserSummary> findSummaryByUsername(String username) {
        return Optional.ofNullable(toSummary(userMapper.selectSummaryByUsername(username)));
    }

    @Override
    public Optional<UserSummary> findSummaryByEmail(String email) {
        return Optional.ofNullable(toSummary(userMapper.selectSummaryByEmail(email)));
    }

    @Override
    public Optional<UserSecurityProjection> findSecurityProjectionById(UUID userId) {
        return Optional.ofNullable(toSecurityProjection(userMapper.selectSecurityProjectionById(userId)));
    }

    @Override
    public List<UserSummary> listSummariesByIds(List<UUID> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return List.of();
        }
        List<UUID> ids = userIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .limit(200)
                .toList();
        if (ids.isEmpty()) {
            return List.of();
        }

        List<UserDataObject> rows = userMapper.selectUserSummariesByIds(ids);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        Map<UUID, UserSummary> byId = new LinkedHashMap<>();
        for (UserDataObject row : rows) {
            UserSummary summary = toSummary(row);
            if (summary != null && summary.id() != null) {
                byId.put(summary.id(), summary);
            }
        }

        List<UserSummary> ordered = new ArrayList<>();
        for (UUID id : ids) {
            UserSummary summary = byId.get(id);
            if (summary != null) {
                ordered.add(summary);
            }
        }
        return ordered;
    }

    @Override
    public void updateHeaderUrl(UUID userId, String headerUrl) {
        int updated = userMapper.updateHeader(userId, headerUrl);
        if (updated <= 0) {
            throw new BusinessException(CommonErrorCode.INTERNAL_ERROR, "更新头像失败");
        }
    }

    @Override
    public void updateRole(UUID userId, int type, long securityVersion) {
        int updated = userMapper.updateType(userId, type, securityVersion);
        if (updated <= 0) {
            throw new BusinessException(CommonErrorCode.INTERNAL_ERROR, "更新用户角色失败");
        }
    }

    @Override
    public void lockRoleManagement() {
        userMapper.selectSecurityVersionCounterForUpdate(USER_SECURITY_VERSION_COUNTER_ID);
    }

    @Override
    public boolean updatePasswordIfSecurityVersion(
            UUID userId,
            String encodedPassword,
            long securityVersion,
            long expectedSecurityVersion
    ) {
        return userMapper.updatePasswordIfSecurityVersion(
                userId,
                encodedPassword,
                securityVersion,
                expectedSecurityVersion
        ) == 1;
    }

    @Override
    public void updateModerationUntil(
            UUID userId,
            Instant muteUntil,
            Instant banUntil,
            long policyVersion,
            long securityVersion,
            long expectedPolicyVersion
    ) {
        int updated = userMapper.updateModerationUntil(
                userId,
                muteUntil == null ? null : Date.from(muteUntil),
                banUntil == null ? null : Date.from(banUntil),
                policyVersion,
                securityVersion,
                expectedPolicyVersion
        );
        if (updated <= 0) {
            throw new BusinessException(
                    com.nowcoder.community.user.exception.UserErrorCode.USER_MODERATION_CONFLICT
            );
        }
        userMapper.insertPolicyVersionLog(
                policyVersion,
                userId,
                true,
                muteUntil == null ? null : Date.from(muteUntil),
                banUntil == null ? null : Date.from(banUntil)
        );
    }

    @Override
    public List<UserModerationStatus> scanModerationStatesAtVersionAfterId(
            long snapshotVersion,
            UUID afterUserId,
            int limit
    ) {
        if (snapshotVersion < 0L) {
            throw new IllegalArgumentException("snapshotVersion must be non-negative");
        }
        UUID normalizedAfterId = afterUserId == null ? new UUID(0L, 0L) : afterUserId;
        int normalizedLimit = Math.min(500, Math.max(1, limit));
        List<UserDataObject> rows = userMapper.selectModerationUsersAtVersionAfterId(
                snapshotVersion,
                normalizedAfterId,
                normalizedLimit
        );
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<UserModerationStatus> statuses = new ArrayList<>(rows.size());
        for (UserDataObject row : rows) {
            if (row == null || row.getId() == null) {
                continue;
            }
            statuses.add(new UserModerationStatus(
                    row.getId(),
                    toInstant(row.getMuteUntil()),
                    toInstant(row.getBanUntil()),
                    row.getPolicyVersion()
            ));
        }
        return statuses;
    }

    @Override
    public long nextUserPolicyVersion(UUID userId) {
        long current = userMapper.selectPolicyVersionCounterForUpdate(USER_POLICY_VERSION_COUNTER_ID);
        long next = current + 1L;
        userMapper.updatePolicyVersionCounter(USER_POLICY_VERSION_COUNTER_ID, next);
        return next;
    }

    @Override
    public long currentUserPolicyVersion() {
        return userMapper.selectPolicyVersionCounter(USER_POLICY_VERSION_COUNTER_ID);
    }

    @Override
    public long nextUserSecurityVersion(UUID userId) {
        long current = userMapper.selectSecurityVersionCounterForUpdate(USER_SECURITY_VERSION_COUNTER_ID);
        Long persistedValue = userId == null ? null : userMapper.selectSecurityVersionById(userId);
        long persisted = persistedValue == null ? 0L : persistedValue;
        long next = Math.max(current, persisted) + 1L;
        userMapper.updateSecurityVersionCounter(USER_SECURITY_VERSION_COUNTER_ID, next);
        return next;
    }

    @Override
    public InsertResult insertUser(UserAccount user) {
        try {
            int inserted = userMapper.insertUser(toDataObject(user));
            return inserted > 0 ? InsertResult.CREATED : InsertResult.CONFLICT;
        } catch (DuplicateKeyException exception) {
            return InsertResult.ALREADY_EXISTS;
        } catch (DataIntegrityViolationException exception) {
            return InsertResult.CONFLICT;
        }
    }

    private UserAccount toAccount(UserDataObject row) {
        if (row == null || row.getId() == null) {
            return null;
        }
        return new UserAccount(
                row.getId(),
                row.getUsername(),
                row.getPassword(),
                row.getSalt(),
                row.getEmail(),
                row.getType(),
                row.getStatus(),
                row.getHeaderUrl(),
                row.getCreateTime(),
                toInstant(row.getMuteUntil()),
                toInstant(row.getBanUntil()),
                row.getPolicyVersion(),
                row.getSecurityVersion()
        );
    }

    private UserDataObject toDataObject(UserAccount user) {
        UserDataObject row = new UserDataObject();
        row.setId(user.id());
        row.setUsername(user.username());
        row.setPassword(user.encodedPassword());
        row.setSalt(user.salt());
        row.setEmail(user.email());
        row.setType(user.type());
        row.setStatus(user.status());
        row.setHeaderUrl(user.headerUrl());
        row.setCreateTime(user.createTime());
        row.setMuteUntil(user.muteUntil() == null ? null : Date.from(user.muteUntil()));
        row.setBanUntil(user.banUntil() == null ? null : Date.from(user.banUntil()));
        row.setPolicyVersion(user.policyVersion());
        row.setSecurityVersion(user.securityVersion());
        return row;
    }

    private UserSummary toSummary(UserDataObject row) {
        if (row == null || row.getId() == null) {
            return null;
        }
        return new UserSummary(row.getId(), row.getUsername(), row.getHeaderUrl(), row.getType());
    }

    private UserProfile toProfile(UserDataObject row) {
        if (row == null || row.getId() == null) {
            return null;
        }
        return new UserProfile(
                row.getId(),
                row.getUsername(),
                row.getHeaderUrl(),
                row.getType(),
                row.getStatus(),
                row.getCreateTime()
        );
    }

    private UserSecurityProjection toSecurityProjection(UserDataObject row) {
        if (row == null || row.getId() == null) {
            return null;
        }
        return new UserSecurityProjection(
                row.getId(),
                row.getStatus(),
                toInstant(row.getBanUntil()),
                row.getSecurityVersion()
        );
    }

    private Instant toInstant(Date value) {
        return value == null ? null : value.toInstant();
    }

}
