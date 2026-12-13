package com.ticket.common.security.identity;

import com.ticket.common.core.context.CurrentUser;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTVerifier;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.interfaces.DecodedJWT;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class ServiceIdentity {

    public static final String CALLER_ATTRIBUTE = ServiceIdentity.class.getName() + ".caller";

    public static final String GATEWAY = "ticket-gateway";

    private static final String GATEWAY_REQUEST = "gateway-request";
    private static final Duration TOKEN_LIFETIME = Duration.ofSeconds(60);
    private static final Duration REFRESH_MARGIN = Duration.ofSeconds(20);

    private final String service;
    private final Algorithm signer;
    private final Map<String, JWTVerifier> verifiers;
    private final Map<String, ServiceToken> outgoing = new ConcurrentHashMap<>();

    public ServiceIdentity(@Value("${spring.application.name:}") String service,
                           @Value("${ticket.service-identity.private-key:${TICKET_SERVICE_IDENTITY_PRIVATE_KEY:}}") String privateKey,
                           @Value("${ticket.service-identity.public-keys:${TICKET_SERVICE_IDENTITY_PUBLIC_KEYS:}}") String publicKeys) {
        this.service = service;
        try {
            KeyFactory rsa = KeyFactory.getInstance("RSA");
            signer = privateKey.isBlank() ? null : signingAlgorithm(rsa, Path.of(privateKey));
            verifiers = publicKeys.isBlank() ? Map.of() : loadVerifiers(rsa, Path.of(publicKeys));
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException("无法加载服务身份密钥：" + service, e);
        }
    }

    public void requireSigner() {
        if (signer == null || service.isBlank()) {
            throw new IllegalStateException("未配置服务签名私钥：" + service);
        }
    }

    public String gatewayToken(String audience, String method, String path, CurrentUser user) {
        Instant now = Instant.now();
        var builder = JWT.create().
                withIssuer(service).
                withAudience(audience).
                withIssuedAt(now).
                withExpiresAt(now.plusSeconds(15)).
                withClaim("use", GATEWAY_REQUEST).
                withClaim("method", method).
                withClaim("path", path);
        if (user != null) {
            builder.withSubject(user.userId().toString()).
                    withClaim("role", user.role()).
                    withJWTId(user.sessionId());
        }
        return builder.sign(signer);
    }

    public Optional<GatewayRequest> verifyGateway(String token, String method, String path, String traceId) {
        return verify(token).
                filter(jwt -> GATEWAY.equals(jwt.getIssuer())
                        && GATEWAY_REQUEST.equals(jwt.getClaim("use").asString())
                        && method.equals(jwt.getClaim("method").asString())
                        && path.equals(jwt.getClaim("path").asString())).
                map(jwt -> new GatewayRequest(jwt.getSubject() == null ? null
                        : new CurrentUser(Long.valueOf(jwt.getSubject()), jwt.getClaim("role").asString(),
                                traceId, jwt.getId())));
    }

    public record GatewayRequest(CurrentUser user) {
    }

    public static boolean protects(String path) {
        return path.equals("/internal") || path.startsWith("/internal/")
                || path.equals("/channel/internal") || path.startsWith("/channel/internal/");
    }

    public String tokenFor(String audience) {
        requireSigner();
        Instant now = Instant.now();
        return outgoing.compute(audience, (target, previous) -> {
            if (previous != null && now.isBefore(previous.refreshAt())) {
                return previous;
            }
            Instant expires = now.plus(TOKEN_LIFETIME);
            String token = JWT.create().withIssuer(service).withAudience(target)
                    .withIssuedAt(now).withExpiresAt(expires).sign(signer);
            return new ServiceToken(token, expires.minus(REFRESH_MARGIN));
        }).value();
    }

    /** 校验内部调用令牌；无法确认调用方身份时返回空，由调用方统一拒绝请求 */
    public Optional<String> verifyCaller(String token) {
        return verify(token).
                filter(jwt -> jwt.getClaim("use").isMissing() && !GATEWAY.equals(jwt.getIssuer())).
                map(DecodedJWT::getIssuer);
    }

    private Optional<DecodedJWT> verify(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        try {
            String claimedIssuer = JWT.decode(token).getIssuer();
            JWTVerifier verifier = claimedIssuer == null ? null : verifiers.get(claimedIssuer);
            if (verifier == null) {
                return Optional.empty();
            }
            DecodedJWT verified = verifier.verify(token);
            Instant issuedAt = verified.getIssuedAtAsInstant();
            Instant expiresAt = verified.getExpiresAtAsInstant();
            if (issuedAt == null || expiresAt == null) {
                return Optional.empty();
            }
            Duration lifetime = Duration.between(issuedAt, expiresAt);
            if (lifetime.isPositive() && lifetime.compareTo(TOKEN_LIFETIME) <= 0) {
                return Optional.of(verified);
            }
            return Optional.empty();
        } catch (JWTVerificationException e) {
            // 令牌伪造/过期/密钥不匹配：统一按“无法确认身份”处理，不区分具体原因
            return Optional.empty();
        }
    }

    private Map<String, JWTVerifier> loadVerifiers(KeyFactory rsa, Path publicKeys)
            throws IOException, GeneralSecurityException {
        Map<String, JWTVerifier> trusted = new HashMap<>();
        try (var files = Files.list(publicKeys)) {
            for (Path file : files.filter(path -> path.getFileName().toString().endsWith(".pub")).toList()) {
                String name = file.getFileName().toString();
                String issuer = name.substring(0, name.length() - ".pub".length());
                RSAPublicKey publicKey = (RSAPublicKey) rsa.generatePublic(new X509EncodedKeySpec(keyBytes(file)));
                JWTVerifier verifier = JWT.require(Algorithm.RSA256(publicKey, null))
                        .withIssuer(issuer).withAudience(service)
                        .withClaimPresence("iat").withClaimPresence("exp")
                        .acceptIssuedAt(3).build();
                trusted.put(issuer, verifier);
            }
        }
        return Map.copyOf(trusted);
    }

    private Algorithm signingAlgorithm(KeyFactory rsa, Path path) throws GeneralSecurityException, IOException {
        RSAPrivateKey key = (RSAPrivateKey) rsa.generatePrivate(new PKCS8EncodedKeySpec(keyBytes(path)));
        return Algorithm.RSA256(null, key);
    }

    private byte[] keyBytes(Path file) throws IOException {
        return Base64.getDecoder().decode(Files.readString(file).strip());
    }

    private record ServiceToken(String value, Instant refreshAt) {
    }
}
