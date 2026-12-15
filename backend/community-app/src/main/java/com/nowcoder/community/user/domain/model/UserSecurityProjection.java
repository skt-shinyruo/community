package com.nowcoder.community.user.domain.model;

import java.time.Instant;
import java.util.UUID;

public record UserSecurityProjection(
        UUID userId,
        int status,
        Instant banUntil,
        long securityVersion
) {
}
