package com.ticket.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.dockerjava.api.DockerClient;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.ticket.common.core.util.ServiceIdentityKeys;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.MountableFile;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 集成测试基础设施：拉起 MySQL/Redis/Jaeger 容器与各服务进程（Kafka 已移除），
 * 提供 HTTP 请求、数据库查询、轮询等待等工具方法，测试结束统一回收资源。
 */
final class TicketStack implements AutoCloseable {
    static final Path ROOT = Path.of("..").toAbsolutePath().normalize();
    static final List<String> SERVICES = List.of("user", "program", "trade", "pay");
    static final boolean TRACE_SEATS = Boolean.getBoolean("ticket.benchmark.trace");
    private static final String MYSQL_DATABASE = "ticket_user";
    private static final Duration SERVICE_STARTUP_TIMEOUT = Duration.ofSeconds(240);

    private final String mysqlPassword = UUID.randomUUID().toString();
    private final String jwtSecret = UUID.randomUUID() + ":" + UUID.randomUUID();
    private final String dataKey = Base64.getEncoder().encodeToString(new SecureRandom().generateSeed(32));
    private final String ticketIdHmacKey = Base64.getEncoder().encodeToString(new SecureRandom().generateSeed(32));
    private final String ticketQrSigningKey = Base64.getEncoder().encodeToString(new SecureRandom().generateSeed(32));
    final MySQLContainer mysql = new MySQLContainer("mysql:8.4").
            withDatabaseName(MYSQL_DATABASE).withUsername("ticket").withPassword(mysqlPassword).
            withEnv("MYSQL_ROOT_HOST", "%");
    final GenericContainer<?> redis = new GenericContainer<>("redis:7.4").withExposedPorts(6379);
    private final String rabbitmqPassword = UUID.randomUUID().toString();
    final GenericContainer<?> rabbitmq = new GenericContainer<>("rabbitmq:4-management").
            withExposedPorts(5672, 15672).
            withEnv("RABBITMQ_DEFAULT_USER", "ticket").
            withEnv("RABBITMQ_DEFAULT_PASS", rabbitmqPassword).
            waitingFor(Wait.forLogMessage(".*Server startup complete.*", 1));
    private final GenericContainer<?> tracing = new GenericContainer<>("jaegertracing/all-in-one:1.66.0").
            withEnv("COLLECTOR_OTLP_ENABLED", "true").withExposedPorts(4318, 16686);

    private final Map<String, Integer> ports = new LinkedHashMap<>();
    private final Map<String, Process> applications = new LinkedHashMap<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    final ObjectMapper json = new ObjectMapper();
    private final Path logs;
    private final Path identityKeys;
    private HttpServer alertFixture;
    final AtomicBoolean fixtureDown = new AtomicBoolean();
    final AtomicInteger webhookAttempts = new AtomicInteger();
    final AtomicInteger webhookDeliveries = new AtomicInteger();

    private Path userBenchmarkJar;

    TicketStack(Path logs, Path userBenchmarkJar) {
        this(logs);
        this.userBenchmarkJar = userBenchmarkJar;
    }

    TicketStack(Path logs) {
        this.logs = logs;
        this.identityKeys = logs.resolve("identities");
    }

    void start(boolean benchmark) throws Exception {
        start(benchmark, !benchmark, Map.of(), false);
    }

    void start(boolean benchmark, boolean rateLimit, Map<String, List<String>> serviceArguments) throws Exception {
        start(benchmark, rateLimit, serviceArguments, false);
    }

    /** 购票页会查询通知，保留网关限流，省去与该链路无关的追踪、监控和 AI 进程。 */
    void startBrowserPurchase() throws Exception {
        start(true, true, Map.of(), true);
    }

    void startWithNotification() throws Exception {
        startWithNotification(Map.of());
    }

    /**
     * 以通知中心为必需服务启动，并允许为某个服务追加启动参数（例如 SMTP 配置）。
     */
    void startWithNotification(Map<String, List<String>> serviceArguments) throws Exception {
        start(false, true, serviceArguments, true);
    }

    /**
     * 通知投递域容量基准：只启动交易/支撑服务与通知中心，不启动运维台、Agent 和链路追踪，
     * 降低基准时其他进程对投递吞吐的干扰。
     */
    void startWithNotificationBenchmark(Map<String, List<String>> serviceArguments) throws Exception {
        start(true, false, serviceArguments, true);
    }

    void setNotificationBinding(boolean bound) throws Exception {
        String endpoint = "http://" + rabbitmq.getHost() + ":" + rabbitmq.getMappedPort(15672)
                + "/api/bindings/%2F/e/ticket.notification.exchange/q/ticket.notification.queue";
        String auth = Base64.getEncoder().encodeToString(("ticket:" + rabbitmqPassword).
                getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var request = HttpRequest.newBuilder().timeout(Duration.ofSeconds(10)).
                header("Authorization", "Basic " + auth).header("Content-Type", "application/json");
        if (bound) {
            request.uri(URI.create(endpoint)).POST(HttpRequest.BodyPublishers.ofString(
                    "{\"routing_key\":\"ticket.notification\",\"arguments\":{}}"));
        } else {
            request.uri(URI.create(endpoint + "/ticket.notification")).DELETE();
        }
        int status = http.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        if (status / 100 != 2) {
            throw new IllegalStateException("更新测试队列绑定失败 HTTP " + status);
        }
    }

    /**
     * 直接通过 Docker API 暂停/恢复同一个 broker 容器，保留容器、端口和已声明的队列，
     * 用来验证 broker 不可用时 Outbox 退避重试、恢复后补发。Testcontainers 的 stop() 会删除容器。
     */
    void pauseRabbitMq() {
        DockerClient client = DockerClientFactory.instance().client();
        client.pauseContainerCmd(rabbitmq.getContainerId()).exec();
    }

    void resumeRabbitMq() throws Exception {
        DockerClient client = DockerClientFactory.instance().client();
        client.unpauseContainerCmd(rabbitmq.getContainerId()).exec();
        await("RabbitMQ 恢复", Duration.ofSeconds(90), () -> {
            try {
                return rabbitmq.execInContainer("rabbitmq-diagnostics", "-q", "ping").getExitCode() == 0;
            } catch (Exception e) {
                return false;
            }
        });
    }

    private void start(boolean benchmark, boolean rateLimit, Map<String, List<String>> serviceArguments,
                       boolean notification) throws Exception {
        if (TRACE_SEATS) {
            mysql.withCommand("--performance-schema-events-statements-history-long-size=40000");
        }
        Stream<GenericContainer<?>> containers = benchmark && !TRACE_SEATS ? Stream.of(mysql, redis, rabbitmq)
                : Stream.of(mysql, redis, rabbitmq, tracing);
        Startables.deepStart(containers).join();
        List<String> schemas = new ArrayList<>(List.of("01_ticket_user", "02_ticket_program", "03_ticket_trade",
                "04_ticket_pay", "05_ticket_agent"));
        if (!benchmark) {
            schemas.add("06_ticket_admin");
            startAlertFixture();
        }
        if (notification) {
            schemas.add("08_ticket_notification");
        }
        for (String schema : schemas) {
            String name = schema + ".sql";
            mysql.copyFileToContainer(MountableFile.forHostPath(ROOT.resolve("sql").resolve(name)), "/tmp/" + name);
            var result = mysql.execInContainer("env", "MYSQL_PWD=" + mysqlPassword,
                    "mysql", "-uroot", "--default-character-set=utf8mb4", "--execute=source /tmp/" + name);
            if (result.getExitCode() != 0) {
                throw new IllegalStateException(schema + " 初始化失败：" + result.getStderr());
            }
        }
        ServiceIdentityKeys.generate(identityKeys, "ticket-gateway", "ticket-trade-service", "ticket-pay-service",
                "ticket-agent-service", "ticket-notification-service", "ticket-integration");
        List<String> applicationsToStart = new ArrayList<>(SERVICES);
        if (!benchmark) {
            applicationsToStart.addAll(List.of("admin", "admin-peer", "agent"));
        }
        if (notification) {
            applicationsToStart.add("notification");
        }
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
            startService(app, benchmark, rateLimit, serviceArguments.getOrDefault(app, List.of()));
        }
        for (String app : applicationsToStart) {
            awaitHealthy(app);
        }
    }

    void restartBenchmarkService(String app) throws Exception {
        stop(app);
        startService(app, true, true, List.of());
        awaitHealthy(app);
    }

    private Path tradeBenchmarkJar;

    void upgradeUserService() throws Exception {
        stop("user");
        userBenchmarkJar = null;
        startService("user", true, false, List.of());
        awaitHealthy("user");
    }

    void restartTrade(Path jar, List<String> arguments) throws Exception {
        stop("trade");
        tradeBenchmarkJar = jar;
        startService("trade", true, false, arguments);
        awaitHealthy("trade");
    }

    private void awaitHealthy(String app) throws InterruptedException {
        Path log = logs.resolve(app + ".log");
        try {
            await("服务就绪 " + app + "，日志：" + log, SERVICE_STARTUP_TIMEOUT, () -> {
                if (!applications.get(app).isAlive()) {
                    throw new IllegalStateException(app + " 启动退出，日志：" + log);
                }
                try {
                    return get(app, "/actuator/health", null).json().path("status").asText().equals("UP");
                } catch (IOException e) {
                    return false;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            });
        } catch (AssertionError e) {
            throw new AssertionError(e.getMessage() + System.lineSeparator() + "日志尾部：" + System.lineSeparator()
                    + tail(log), e);
        }
    }

    private static String tail(Path log) {
        try {
            List<String> lines = Files.readAllLines(log, StandardCharsets.UTF_8);
            return String.join(System.lineSeparator(),
                    lines.subList(Math.max(0, lines.size() - 30), lines.size()));
        } catch (IOException e) {
            return "无法读取服务日志：" + e.getMessage();
        }
    }

    private void startService(String app, boolean benchmark, boolean rateLimit, List<String> serviceArguments) throws IOException {
        boolean gateway = app.equals("gateway");
        String instanceService = app.replace("-peer", "");
        boolean admin = instanceService.equals("admin");
        String name = gateway ? "ticket-gateway" : serviceName(instanceService);
        String jarDirectory = System.getProperty("ticket.test.jarDirectory");
        Path jar = (jarDirectory == null ? ROOT.resolve("ticket-services").resolve(name).resolve("target")
                : ROOT.resolve(jarDirectory)).resolve(name + "-1.0.0.jar");
        if (app.equals("user") && userBenchmarkJar != null) {
            jar = userBenchmarkJar;
        }
        if (app.equals("trade") && tradeBenchmarkJar != null) {
            jar = tradeBenchmarkJar;
        }
        List<String> command = new ArrayList<>(List.of(javaExecutable(), "-Xmx384m", "-XX:+UseSerialGC", "-jar", jar.toString(),
                "--server.address=127.0.0.1", "--server.port=" + ports.get(app),
                "--spring.cloud.nacos.config.enabled=false", "--eureka.client.enabled=false",
                "--management.health.elasticsearch.enabled=false",
                "--management.tracing.sampling.probability=" + (benchmark && !TRACE_SEATS ? "0" : "1")));
        command.addAll(serviceArguments);
        if (app.equals("program") && Boolean.getBoolean("ticket.test.stockBatchEnabled")) {
            command.add("--ticket.program.stock.batch-enabled=true");
        }
        if (gateway) {
            command.add("--ticket.gateway.rate-limit.enabled=" + rateLimit);
            for (String service : ports.keySet()) {
                if (!service.equals("gateway") && !service.endsWith("-peer")) {
                    command.add("--spring.cloud.discovery.client.simple.instances." + serviceName(service) + "[0].uri=" + url(service));
                }
            }
        } else if (admin) {
            command.add("--spring.cloud.discovery.client.simple.instances.ticket-alert-fixture[0].uri=" + fixtureUrl());
            command.add("--spring.cloud.discovery.client.simple.instances.ticket-alert-fixture[0].instance-id=shared-fixture");
        } else {
            command.add("--spring.cloud.discovery.enabled=false");
            for (String service : SERVICES) {
                command.add("--spring.cloud.openfeign.client.config." + serviceName(service) + ".url=" + url(service));
            }
            // OrderClient/TicketClient 合并到 ticket-trade-service 后使用不同 contextId，静态 URL 需按 contextId 配置
            command.add("--spring.cloud.openfeign.client.config.orderClient.url=" + url("trade"));
            command.add("--spring.cloud.openfeign.client.config.ticketClient.url=" + url("trade"));
        }
        if (app.equals("pay")) {
            command.add("--spring.profiles.active=local");
        }
        if (!benchmark || TRACE_SEATS) {
            command.add("--management.opentelemetry.tracing.export.otlp.endpoint=" + traceUrl(4318) + "/v1/traces");
        }
        ProcessBuilder process = new ProcessBuilder(command).directory(logs.toFile()).
                redirectErrorStream(true).redirectOutput(logs.resolve(app + ".log").toFile());
        Map<String, String> env = process.environment();
        env.put("MYSQL_HOST", mysql.getHost());
        env.put("MYSQL_PORT", String.valueOf(mysql.getMappedPort(3306)));
        env.put("MYSQL_USER", "root");
        env.put("MYSQL_PASSWORD", mysqlPassword);
        env.put("REDIS_HOST", redis.getHost());
        env.put("REDIS_PORT", String.valueOf(redis.getMappedPort(6379)));
        env.put("JWT_SECRET", jwtSecret);
        env.put("DATA_KEY", dataKey);
        env.put("TICKET_ID_HMAC_KEY", ticketIdHmacKey);
        env.put("TICKET_QR_SIGNING_KEY", ticketQrSigningKey);
        env.put("SESSION_COOKIE_SECURE", "false");
        env.put("BROWSER_ORIGINS", "http://localhost:5173");
        env.put("REDIS_PASSWORD", "");
        env.put("RABBITMQ_HOST", rabbitmq.getHost());
        env.put("RABBITMQ_PORT", String.valueOf(rabbitmq.getMappedPort(5672)));
        env.put("RABBITMQ_USER", "ticket");
        env.put("RABBITMQ_PASSWORD", rabbitmqPassword);
        env.put("RABBITMQ_VHOST", "/");
        env.put("PROGRAM_ES_ENABLED", "false");
        env.put("PROGRAM_BLOOM_ENABLED", "false");
        env.put("TICKET_WORKER_ID", String.valueOf(1 + new ArrayList<>(ports.keySet()).indexOf(app)));
        if (admin) {
            env.put("ADMIN_CHECK_INTERVAL_MS", "500");
            env.put("ADMIN_ALERT_WEBHOOK", fixtureUrl() + "/webhook");
        }
        if (app.equals("agent")) {
            env.put("AI_ENABLED", "false");
            env.put("AI_API_KEY", "");
            env.put("MCP_CLIENT_ENABLED", "false");
        }
        if (!gateway) {
            env.put("TICKET_SERVICE_IDENTITY_PUBLIC_KEYS", identityKeys.resolve("public").toString());
        }
        if (gateway || instanceService.equals("trade") || app.equals("pay") || instanceService.equals("agent")
                || instanceService.equals("notification")) {
            env.put("TICKET_SERVICE_IDENTITY_PRIVATE_KEY", identityKeys.resolve("private").resolve(name + ".key").toString());
        }
        applications.put(app, process.start());
    }

    private void startAlertFixture() throws IOException {
        alertFixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        alertFixture.createContext("/actuator/health", exchange ->
                reply(exchange, 200, fixtureDown.get() ? "{\"status\":\"DOWN\"}" : "{\"status\":\"UP\"}"));
        alertFixture.createContext("/actuator/metrics", exchange -> reply(exchange, 200, "{\"measurements\":[]}"));
        alertFixture.createContext("/webhook", exchange -> {
            exchange.getRequestBody().readAllBytes();
            if (webhookAttempts.incrementAndGet() == 1) {
                reply(exchange, 200, "{\"errcode\":1}");
                return;
            }
            webhookDeliveries.incrementAndGet();
            reply(exchange, 200, "{\"errcode\":0}");
        });
        alertFixture.start();
    }

    private String fixtureUrl() {
        return "http://127.0.0.1:" + alertFixture.getAddress().getPort();
    }

    private static void reply(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var body = exchange.getResponseBody()) {
            body.write(bytes);
        }
    }

    void stop(String app) {
        applications.get(app).destroyForcibly().onExit().join();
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
        return send(HttpRequest.newBuilder(URI.create(traceUrl(16686) + "/api/traces/" + traceId)).GET()).json().
                path("data").path(0);
    }

    HttpResult get(String app, String path, String jwt) throws IOException, InterruptedException {
        return send(request(app, path, jwt).GET());
    }

    HttpResult post(String app, String path, String jwt, Object body) throws IOException, InterruptedException {
        return send(request(app, path, jwt).header("Content-Type", "application/json").
                POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))));
    }

    HttpRequest.Builder request(String app, String path, String jwt) {
        var request = HttpRequest.newBuilder(URI.create(url(app) + path)).timeout(Duration.ofSeconds(12));
        return jwt == null ? request : request.header("Authorization", "Bearer " + jwt);
    }

    HttpResult send(HttpRequest.Builder request) throws IOException, InterruptedException {
        var response = sendRaw(request);
        return new HttpResult(response.statusCode(), json.readTree(response.body()),
                response.headers().firstValue("X-Trace-Id").orElse(""));
    }

    HttpResponse<String> sendRaw(HttpRequest.Builder request) throws IOException, InterruptedException {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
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
        if (alertFixture != null) {
            alertFixture.stop(0);
        }
        applications.values().forEach(Process::destroyForcibly);
        applications.values().forEach(process -> process.onExit().join());
        Stream.of(tracing, rabbitmq, redis, mysql).forEach(GenericContainer::close);
    }

    record HttpResult(int status, JsonNode json, String traceId) {
        JsonNode data() {
            assertThat(status).as(json.toString()).isEqualTo(200);
            assertThat(json.path("code").asInt(-1)).as(json.toString()).isZero();
            return json.path("data");
        }
    }
}
