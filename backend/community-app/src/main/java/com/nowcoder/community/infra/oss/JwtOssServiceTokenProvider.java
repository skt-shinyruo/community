package com.nowcoder.community.infra.oss;

import com.nowcoder.community.common.security.jwt.JwtCodecs;
import com.nowcoder.community.common.security.jwt.JwtProperties;
import com.nowcoder.community.oss.client.OssServiceTokenProvider;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

public final class JwtOssServiceTokenProvider implements OssServiceTokenProvider {

    private final JwtEncoder jwtEncoder;
    private final String issuer;
    private final OssClientProperties properties;
    private final Clock clock;
    private volatile CachedToken cachedToken;

    public JwtOssServiceTokenProvider(
            JwtProperties jwtProperties,
            OssClientProperties properties,
            Clock clock
    ) {
        this.jwtEncoder = JwtCodecs.serviceTokenEncoder(jwtProperties);
        this.issuer = JwtCodecs.resolvedIssuer(jwtProperties);
        this.properties = Objects.requireNonNull(properties, "properties");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public String tokenValue() {
        Instant now = clock.instant();
        CachedToken cached = cachedToken;
        if (cached != null && now.isBefore(cached.refreshAt())) {
            return cached.token();
        }
        synchronized (this) {
            now = clock.instant();
            cached = cachedToken;
            if (cached != null && now.isBefore(cached.refreshAt())) {
                return cached.token();
            }
            Duration ttl = properties.tokenTtl();
            Duration skew = ttl.compareTo(Duration.ofSeconds(30)) > 0
                    ? Duration.ofSeconds(30)
                    : ttl.dividedBy(2);
            Instant refreshAt = now.plus(ttl).minus(skew);
            if (!refreshAt.isAfter(now)) {
                refreshAt = now;
            }
            String token = encode(now);
            cachedToken = new CachedToken(token, refreshAt);
            return token;
        }
    }

    private String encode(Instant issuedAt) {
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(properties.serviceSubject())
                .audience(List.of(properties.audience()))
                .claim("scope", properties.scope())
                .issuedAt(issuedAt)
                .expiresAt(issuedAt.plus(properties.tokenTtl()))
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256)
                .type(JwtCodecs.SERVICE_TOKEN_TYPE)
                .build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    private record CachedToken(String token, Instant refreshAt) {
    }
}
