package com.ticket.common.core.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.util.Arrays;
import java.util.Base64;

import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** 本地或部署脚本离线生成 RSA 服务身份密钥。 */
public final class ServiceIdentityKeys {

    private static final String[] SERVICES = {
            "ticket-gateway", "ticket-trade-service", "ticket-pay-service", "ticket-agent-service",
            "ticket-notification-service"
    };

    private ServiceIdentityKeys() {
    }

    public static void main(String[] args) throws IOException, GeneralSecurityException {
        if (args.length == 0) {
            throw new IllegalArgumentException("用法：ServiceIdentityKeys.java <密钥目录> [服务名 ...]");
        }
        generate(Path.of(args[0]), args.length == 1 ? SERVICES : Arrays.copyOfRange(args, 1, args.length));
    }

    public static void generate(Path directory, String... services) throws IOException, GeneralSecurityException {
        Path privateDir = Files.createDirectories(directory.resolve("private"));
        Path publicDir = Files.createDirectories(directory.resolve("public"));
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        for (String service : services) {
            if (!service.matches("[a-z0-9-]+")) {
                throw new IllegalArgumentException("服务名只能包含小写字母、数字和中划线");
            }
            Path privateFile = privateDir.resolve(service + ".key");
            Path publicFile = publicDir.resolve(service + ".pub");
            if (Files.exists(privateFile) && Files.exists(publicFile)) {
                continue;
            }
            if (Files.exists(privateFile) || Files.exists(publicFile)) {
                throw new IOException("服务仅存在一份密钥文件：" + service);
            }
            var keys = generator.generateKeyPair();
            if (Files.getFileStore(privateDir).supportsFileAttributeView("posix")) {
                Files.createFile(privateFile, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            } else {
                Files.createFile(privateFile);
            }
            Files.writeString(privateFile, Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()));
            Files.writeString(publicFile, Base64.getEncoder().encodeToString(keys.getPublic().getEncoded()), CREATE_NEW);
        }
    }
}
