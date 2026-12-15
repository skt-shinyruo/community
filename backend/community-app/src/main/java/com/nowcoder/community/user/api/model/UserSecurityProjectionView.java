package com.nowcoder.community.user.api.model;

import java.time.Instant;
import java.util.UUID;

public record UserSecurityProjectionView(
        UUID userId,
        int status,
        Instant banUntil,
        long securityVersion,
        boolean loginAllowed
) {
}
