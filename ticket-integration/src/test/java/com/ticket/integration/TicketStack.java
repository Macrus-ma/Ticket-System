package com.ticket.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.core.util.ServiceIdentityKeys;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.MountableFile;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 集成测试基础设施：拉起 MySQL/Redis/Kafka/Jaeger 容器与各服务进程，
 * 提供 HTTP 请求、数据库查询、轮询等待等工具方法，测试结束统一回收资源。
 */
final class TicketStack implements AutoCloseable {
    static final Path ROOT = Path.of("..").toAbsolutePath().normalize();
    static final List<String> SERVICES = List.of("user", "program", "order", "pay");
    private static final String MYSQL_DATABASE = "ticket_user";

    private final String mysqlPassword = UUID.randomUUID().toString();
    private final String jwtSecret = UUID.randomUUID() + ":" + UUID.randomUUID();
    private final String dataKey = Base64.getEncoder().encodeToString(new SecureRandom().generateSeed(32));
    final MySQLContainer mysql = new MySQLContainer("mysql:8.4")
            .withDatabaseName(MYSQL_DATABASE).withUsername("ticket").withPassword(mysqlPassword)
            .withEnv("MYSQL_ROOT_HOST", "%");
    final GenericContainer<?> redis = new GenericContainer<>("redis:7.4").withExposedPorts(6379);
    final KafkaContainer kafka = new KafkaContainer("apache/kafka:3.9.1");
    private final GenericContainer<?> tracing = new GenericContainer<>("jaegertracing/all-in-one:1.66.0")
            .withEnv("COLLECTOR_OTLP_ENABLED", "true").withExposedPorts(4318, 16686);

    private final Map<String, Integer> ports = new LinkedHashMap<>();
    private final Map<String, Process> applications = new LinkedHashMap<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    final ObjectMapper json = new ObjectMapper();
    private final Path logs;
    private final Path identityKeys;

    TicketStack(Path logs) {
        this.logs = logs;
        this.identityKeys = logs.resolve("identities");
    }

    void start(boolean benchmark) throws Exception {
        Stream<GenericContainer<?>> containers = benchmark ? Stream.of(mysql, redis, kafka)
                : Stream.of(mysql, redis, kafka, tracing);
        Startables.deepStart(containers).join();
        for (String schema : List.of("01_ticket_user", "03_ticket_program", "04_ticket_order", "05_ticket_pay")) {
            String name = schema + ".sql";
            mysql.copyFileToContainer(MountableFile.forHostPath(ROOT.resolve("sql").resolve(name)), "/tmp/" + name);
            var result = mysql.execInContainer("env", "MYSQL_PWD=" + mysqlPassword,
                    "mysql", "-uroot", "--default-character-set=utf8mb4", "--execute=source /tmp/" + name);
            if (result.getExitCode() != 0) {
                throw new IllegalStateException(schema + " 初始化失败：" + result.getStderr());
            }
        }
        ServiceIdentityKeys.generate(identityKeys, "ticket-order-service", "ticket-pay-service", "ticket-integration");
        List<String> applicationsToStart = new ArrayList<>(SERVICES);
        applicationsToStart.add("gateway");
        List<ServerSocket> reservations = new ArrayList<>();
        try {
            for (String app : applicationsToStart) {
                var socket = new ServerSocket(0);
                reservations.add(socket);
                ports.put(app, socket.getLocalPort());
            }
        } finally {
            for (ServerSocket socket : reservations) {
                socket.close();
            }
        }
        for (String app : applicationsToStart) {
            startService(app, benchmark);
        }
        for (String app : applicationsToStart) {
            await("服务就绪 " + app + "，日志：" + logs.resolve(app + ".log"), Duration.ofSeconds(120), () -> {
                if (!applications.get(app).isAlive()) {
                    throw new IllegalStateException(app + " 启动退出，日志：" + logs.resolve(app + ".log"));
                }
                try {
                    return get(app, "/actuator/health", null).json().path("status").asText().equals("UP");
                } catch (IOException | InterruptedException e) {
                    return false;
                }
            });
        }
    }

    private void startService(String app, boolean benchmark) throws IOException {
        boolean gateway = app.equals("gateway");
        String name = gateway ? "ticket-gateway" : serviceName(app);
        Path jar = ROOT.resolve("ticket-services").resolve(name).resolve("target").resolve(name + "-1.0.0.jar");
        List<String> command = new ArrayList<>(List.of(javaExecutable(), "-Xmx384m", "-XX:+UseSerialGC", "-jar", jar.toString(),
                "--server.address=127.0.0.1", "--server.port=" + ports.get(app),
                "--spring.cloud.nacos.config.enabled=false", "--eureka.client.enabled=false",
                "--management.tracing.sampling.probability=" + (benchmark ? "0" : "1")));
        if (gateway) {
            for (String service : SERVICES) {
                command.add("--spring.cloud.discovery.client.simple.instances." + serviceName(service) + "[0].uri=" + url(service));
            }
        } else {
            command.add("--spring.cloud.discovery.enabled=false");
            for (String service : SERVICES) {
                command.add("--spring.cloud.openfeign.client.config." + serviceName(service) + ".url=" + url(service));
            }
        }
        if (app.equals("pay")) {
            command.add("--spring.profiles.active=local");
        }
        if (benchmark) {
            command.add("--ticket.gateway.rate-limit.enabled=false");
        } else {
            command.add("--management.opentelemetry.tracing.export.otlp.endpoint=" + traceUrl(4318) + "/v1/traces");
        }
        ProcessBuilder process = new ProcessBuilder(command).directory(logs.toFile())
                .redirectErrorStream(true).redirectOutput(logs.resolve(app + ".log").toFile());
        Map<String, String> env = process.environment();
        env.put("MYSQL_HOST", mysql.getHost());
        env.put("MYSQL_PORT", String.valueOf(mysql.getMappedPort(3306)));
        env.put("MYSQL_USER", "root");
        env.put("MYSQL_PASSWORD", mysqlPassword);
        env.put("REDIS_HOST", redis.getHost());
        env.put("REDIS_PORT", String.valueOf(redis.getMappedPort(6379)));
        env.put("KAFKA_BOOTSTRAP_SERVERS", kafka.getBootstrapServers());
        env.put("JWT_SECRET", jwtSecret);
        env.put("DATA_KEY", dataKey);
        env.put("PROGRAM_ES_ENABLED", "false");
        env.put("PROGRAM_BLOOM_ENABLED", "false");
        env.put("TICKET_WORKER_ID", String.valueOf(1 + SERVICES.indexOf(app)));
        if (!gateway) {
            env.put("TICKET_SERVICE_IDENTITY_PUBLIC_KEYS", identityKeys.resolve("public").toString());
        }
        if (app.equals("order") || app.equals("pay")) {
            env.put("TICKET_SERVICE_IDENTITY_PRIVATE_KEY", identityKeys.resolve("private").resolve(name + ".key").toString());
        }
        applications.put(app, process.start());
    }

    static String javaExecutable() {
        String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        return Path.of(System.getProperty("java.home"), "bin", executable).toString();
    }

    String url(String app) {
        return "http://127.0.0.1:" + ports.get(app);
    }

    private String traceUrl(int port) {
        return "http://" + tracing.getHost() + ":" + tracing.getMappedPort(port);
    }

    JsonNode trace(String traceId) throws IOException, InterruptedException {
        return send(HttpRequest.newBuilder(URI.create(traceUrl(16686) + "/api/traces/" + traceId)).GET()).json()
                .path("data").path(0);
    }

    HttpResult get(String app, String path, String jwt) throws IOException, InterruptedException {
        return send(request(app, path, jwt).GET());
    }

    HttpResult post(String app, String path, String jwt, Object body) throws IOException, InterruptedException {
        return send(request(app, path, jwt).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))));
    }

    HttpRequest.Builder request(String app, String path, String jwt) {
        var request = HttpRequest.newBuilder(URI.create(url(app) + path)).timeout(Duration.ofSeconds(12));
        return jwt == null ? request : request.header("Authorization", "Bearer " + jwt);
    }

    HttpResult send(HttpRequest.Builder request) throws IOException, InterruptedException {
        var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new HttpResult(response.statusCode(), json.readTree(response.body()),
                response.headers().firstValue("X-Trace-Id").orElse(""));
    }

    Connection database() throws SQLException {
        return DriverManager.getConnection(mysql.getJdbcUrl(), "root", mysqlPassword);
    }

    Path identities() {
        return identityKeys;
    }

    Path logs() {
        return logs;
    }

    static String serviceName(String app) {
        return "ticket-" + app + "-service";
    }

    static void await(String description, Duration timeout, BooleanSupplier ready) throws InterruptedException {
        long expires = System.nanoTime() + timeout.toNanos();
        do {
            if (ready.getAsBoolean()) {
                return;
            }
            Thread.sleep(200);
        } while (System.nanoTime() < expires);
        throw new AssertionError("等待超时：" + description);
    }

    @Override
    public void close() {
        applications.values().forEach(Process::destroyForcibly);
        applications.values().forEach(process -> process.onExit().join());
        Stream.of(tracing, kafka, redis, mysql).forEach(GenericContainer::close);
    }

    record HttpResult(int status, JsonNode json, String traceId) {
        JsonNode data() {
            assertThat(status).as(json.toString()).isEqualTo(200);
            assertThat(json.path("code").asInt(-1)).as(json.toString()).isZero();
            return json.path("data");
        }
    }
}
