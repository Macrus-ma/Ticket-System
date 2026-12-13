package com.ticket.common.security.jwt;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTVerifier;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.CurrentUser;
import com.ticket.common.core.exception.UnauthorizedException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * JWT 签发与校验。网关负责校验并向下游传 Header，业务服务只在需要时解析。
 */
public class JwtTokenProvider {

    private static final String CLAIM_ROLE = "role";

    private final JwtProperties properties;
    private final Algorithm algorithm;
    private final JWTVerifier verifier;

    public JwtTokenProvider(JwtProperties properties) {
        if (properties.getSecret() == null || properties.getSecret().length() < 32) {
            throw new IllegalStateException("ticket.jwt.secret 未配置或长度不足 32 位，请通过环境变量 JWT_SECRET 注入");
        }
        this.properties = properties;
        this.algorithm = Algorithm.HMAC256(properties.getSecret());
        this.verifier = JWT.require(algorithm).withIssuer(properties.getIssuer()).build();
    }

    public String createToken(Long userId, String role) {
        return createToken(userId, role, UUID.randomUUID().toString());
    }

    public String createToken(Long userId, String role, String sessionId) {
        Instant now = Instant.now();
        return JWT.create().
                withIssuer(properties.getIssuer()).
                withSubject(String.valueOf(userId)).
                withJWTId(sessionId).
                withClaim(CLAIM_ROLE, role).
                withIssuedAt(now).
                withExpiresAt(now.plus(properties.getExpireMinutes(), ChronoUnit.MINUTES)).
                sign(algorithm);
    }

    /**
     * 解析并校验 token，失败统一抛 401，不向调用方泄露具体校验失败原因。
     */
    public CurrentUser parse(String token) {
        try {
            DecodedJWT jwt = verifier.verify(token);
            Long userId = Long.valueOf(jwt.getSubject());
            String role = jwt.getClaim(CLAIM_ROLE).asString();
            return new CurrentUser(userId, role == null ? "USER" : role, null, jwt.getId());
        } catch (JWTVerificationException | NumberFormatException e) {
            throw new UnauthorizedException(ResultCode.TOKEN_INVALID.getMessage());
        }
    }
}
