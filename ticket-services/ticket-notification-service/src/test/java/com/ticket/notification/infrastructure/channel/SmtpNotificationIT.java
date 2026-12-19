package com.ticket.notification.infrastructure.channel;

import com.ticket.api.user.dto.UserContactDTO;
import com.ticket.common.core.api.PageResult;
import com.ticket.notification.application.NotificationAuditService;
import com.ticket.notification.application.NotificationDeliveryDispatcher;
import com.ticket.notification.application.NotificationPreferenceService;
import com.ticket.notification.application.NotificationRecipientResolver;
import com.ticket.notification.application.support.NotificationChannelRegistry;
import com.ticket.notification.application.support.NotificationChannelResilienceSettings;
import com.ticket.notification.application.support.NotificationChannelSender;
import com.ticket.notification.application.support.NotificationDeliverySettings;
import com.ticket.notification.application.support.NotificationMetrics;
import com.ticket.notification.domain.channel.DeliveryChannel;
import com.ticket.notification.domain.channel.NotificationPermanentChannelException;
import com.ticket.notification.domain.model.NotificationAudit;
import com.ticket.notification.domain.model.NotificationAuditAction;
import com.ticket.notification.domain.model.NotificationAuditResult;
import com.ticket.notification.domain.model.NotificationDelivery;
import com.ticket.notification.domain.model.NotificationDeliveryStatus;
import com.ticket.notification.domain.model.NotificationPreference;
import com.ticket.notification.domain.repository.NotificationAuditRepository;
import com.ticket.notification.domain.repository.NotificationDeliveryRepository;
import com.ticket.notification.domain.repository.NotificationPreferenceRepository;
import com.ticket.notification.infrastructure.config.NotificationChannelProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 真实 Spring Mail + MailHog + Toxiproxy + 可控 SMTP 桩的渠道集成测试。
 * 验证 SMTP 投递、失败重试、发送超时、渠道熔断和 4xx/5xx 失败分类。
 * 通过 failsafe 在 verify 阶段运行，不进入普通单元测试。
 */
class SmtpNotificationIT {

    static final GenericContainer<?> MAILHOG = new GenericContainer<>("mailhog/mailhog:v1.0.1")
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/api/v2/messages").forPort(8025));

    static final GenericContainer<?> TOXIPROXY = new GenericContainer<>("ghcr.io/shopify/toxiproxy:2.9.0")
            .withExposedPorts(8474, 8666)
            .waitingFor(Wait.forListeningPorts(8474));

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    private static String toxiproxyApi;

    private static String mailhogApi;

    private static int smtpProxyPort;

    @BeforeAll
    static void startProxy() throws Exception {
        MAILHOG.start();
        TOXIPROXY.start();
        toxiproxyApi = "http://" + TOXIPROXY.getHost() + ":" + TOXIPROXY.getMappedPort(8474);
        mailhogApi = "http://" + MAILHOG.getHost() + ":" + MAILHOG.getMappedPort(8025);
        smtpProxyPort = TOXIPROXY.getMappedPort(8666);
        String upstream = mailhogAddress() + ":1025";
        HttpResponse<String> response = request("POST", toxiproxyApi + "/proxies",
                "{\"name\":\"smtp\",\"listen\":\"0.0.0.0:8666\",\"upstream\":\"" + upstream + "\",\"enabled\":true}");
        assertThat(response.statusCode()).as(response.body()).isIn(200, 201);
        await("Toxiproxy SMTP 代理端口可连接", Duration.ofSeconds(10), () -> {
            try (Socket ignored = new Socket()) {
                ignored.connect(new InetSocketAddress("127.0.0.1", smtpProxyPort), 500);
                return true;
            } catch (IOException e) {
                return false;
            }
        });
    }

    @AfterAll
    static void removeProxy() throws Exception {
        try {
            request("DELETE", toxiproxyApi + "/proxies/smtp", null);
        } finally {
            MAILHOG.stop();
            TOXIPROXY.stop();
        }
    }

    @Test
    @DisplayName("通过 MailHog 真实投递并回写真实收件人快照")
    void deliversThroughMailHogAndUpdatesRecipient() throws Exception {
        String email = uniqueEmail();
        InMemoryDeliveryRepository repository = new InMemoryDeliveryRepository();
        repository.events.add(delivery(1L, ""));
        TestHarness harness = harness(repository, email, defaultResilience());
        try {
            harness.dispatcher.dispatch();

            assertThat(repository.events.getFirst().status())
                    .as("投递未成功：%s", repository.events.getFirst().lastError())
                    .isEqualTo(NotificationDeliveryStatus.SENT);
            await("MailHog 收到邮件", Duration.ofSeconds(20), () -> mailHogContains(email, "Ticket issued"));
            NotificationDelivery delivery = repository.events.getFirst();
            assertThat(delivery.attempts()).isEqualTo(1);
            assertThat(delivery.recipient()).isEqualTo(email);
            assertThat(repository.updatedRecipients).containsExactly(email);
        } finally {
            harness.close();
        }
    }

    @Test
    @DisplayName("SMTP 超时后保留待投递，恢复后重试成功")
    void timesOutThenRetriesAfterProxyRecovers() throws Exception {
        String email = uniqueEmail();
        InMemoryDeliveryRepository repository = new InMemoryDeliveryRepository();
        repository.events.add(delivery(1L, ""));
        TestHarness harness = harness(repository, email, defaultResilience());
        addLatencyToxic(5_000);
        try {
            harness.dispatcher.dispatch();

            NotificationDelivery failed = repository.events.getFirst();
            assertThat(failed.status()).isEqualTo(NotificationDeliveryStatus.PENDING);
            assertThat(failed.attempts()).isEqualTo(1);
            assertThat(failed.lastError()).contains("超时");

            removeToxic();
            harness.dispatcher.dispatch();

            assertThat(repository.events.getFirst().status())
                    .as("重试投递未成功：%s", repository.events.getFirst().lastError())
                    .isEqualTo(NotificationDeliveryStatus.SENT);
            await("MailHog 收到重试邮件", Duration.ofSeconds(20), () -> mailHogContains(email, "Ticket issued"));
            NotificationDelivery recovered = repository.events.getFirst();
            assertThat(recovered.status()).isEqualTo(NotificationDeliveryStatus.SENT);
            assertThat(recovered.attempts()).isGreaterThanOrEqualTo(2);
        } finally {
            removeToxic();
            harness.close();
        }
    }

    @Test
    @DisplayName("连续超时打开渠道熔断，后续任务保留待投递且不消耗尝试次数")
    void opensCircuitAndKeepsThirdDeliveryPending() throws Exception {
        String email = uniqueEmail();
        InMemoryDeliveryRepository repository = new InMemoryDeliveryRepository();
        repository.events.add(delivery(1L, ""));
        repository.events.add(delivery(2L, ""));
        repository.events.add(delivery(3L, ""));
        TestHarness harness = harness(repository, email, new NotificationChannelResilienceSettings(
                Duration.ofSeconds(1), 50f, 2, 2, Duration.ofSeconds(1), 1));
        addLatencyToxic(5_000);
        try {
            harness.dispatcher.dispatch();

            assertThat(repository.events.get(0).attempts()).isEqualTo(1);
            assertThat(repository.events.get(1).attempts()).isEqualTo(1);
            NotificationDelivery third = repository.events.get(2);
            assertThat(third.status()).isEqualTo(NotificationDeliveryStatus.PENDING);
            assertThat(third.attempts()).isZero();
            assertThat(third.lastError()).contains("熔断中");
        } finally {
            removeToxic();
            harness.close();
        }
    }

    @Test
    @DisplayName("真实 SMTP 5xx 转永久失败，4xx 仍按临时失败抛出")
    void classifiesRealSmtpResponseCodes() throws Exception {
        try (ScriptedSmtpServer permanent = new ScriptedSmtpServer("550 5.1.1 mailbox unavailable")) {
            SmtpEmailNotificationChannel channel = channel(mailSender("127.0.0.1", permanent.port()), "127.0.0.1");
            assertThatThrownBy(() -> channel.send(message("buyer@example.test")))
                    .isInstanceOf(NotificationPermanentChannelException.class);
        }
        try (ScriptedSmtpServer temporary = new ScriptedSmtpServer("450 4.2.1 mailbox busy")) {
            SmtpEmailNotificationChannel channel = channel(mailSender("127.0.0.1", temporary.port()), "127.0.0.1");
            assertThatThrownBy(() -> channel.send(message("buyer@example.test")))
                    .isInstanceOf(IllegalStateException.class)
                    .isNotInstanceOf(NotificationPermanentChannelException.class);
        }
    }

    private TestHarness harness(InMemoryDeliveryRepository repository, String email,
                                NotificationChannelResilienceSettings resilience) {
        JavaMailSenderImpl mailSender = mailSender("127.0.0.1", smtpProxyPort);
        NotificationChannelProperties properties = smtpProperties();
        SmtpEmailNotificationChannel channel = channel(mailSender, "127.0.0.1", properties);
        NotificationChannelSender sender = new NotificationChannelSender(resilience);
        NotificationDeliveryDispatcher dispatcher = new NotificationDeliveryDispatcher(
                repository,
                new NotificationChannelRegistry(List.of(channel)),
                new NotificationMetrics(new SimpleMeterRegistry()),
                new NotificationPreferenceService(new EmptyPreferenceRepository(),
                        new NotificationAuditService(new EmptyAuditRepository())),
                new NotificationDeliverySettings(100, 30, 3, 100, 300, 1),
                sender,
                new NotificationRecipientResolver(properties, userId -> new UserContactDTO(userId, email, null)));
        return new TestHarness(dispatcher, sender);
    }

    private SmtpEmailNotificationChannel channel(JavaMailSender mailSender, String host) {
        return channel(mailSender, host, smtpProperties());
    }

    private SmtpEmailNotificationChannel channel(JavaMailSender mailSender, String host,
                                                NotificationChannelProperties properties) {
        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory(Map.of("mailSender", mailSender));
        return new SmtpEmailNotificationChannel(beanFactory.getBeanProvider(JavaMailSender.class),
                properties, new NotificationEmailTemplate(), host);
    }

    private NotificationChannelProperties smtpProperties() {
        NotificationChannelProperties properties = new NotificationChannelProperties();
        properties.getEmail().setProvider(NotificationChannelProperties.Email.Provider.SMTP);
        properties.getEmail().setFrom("no-reply@example.test");
        return properties;
    }

    private JavaMailSenderImpl mailSender(String host, int port) {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(host);
        sender.setPort(port);
        sender.setDefaultEncoding(StandardCharsets.UTF_8.name());
        Properties properties = sender.getJavaMailProperties();
        properties.put("mail.smtp.auth", "false");
        properties.put("mail.smtp.localhost", "localhost");
        properties.put("mail.from", "no-reply@example.test");
        properties.put("mail.smtp.connectiontimeout", "5000");
        properties.put("mail.smtp.timeout", "5000");
        properties.put("mail.smtp.writetimeout", "5000");
        return sender;
    }

    private NotificationChannelResilienceSettings defaultResilience() {
        return new NotificationChannelResilienceSettings(
                Duration.ofSeconds(1), 100f, 2, 2, Duration.ofSeconds(1), 1);
    }

    private NotificationDelivery delivery(long id, String recipient) {
        LocalDateTime now = LocalDateTime.now().minusSeconds(1);
        return new NotificationDelivery(id, 100L + id, "TICKET_ISSUED:ORD-" + id, 7L, DeliveryChannel.EMAIL,
                recipient, "Ticket issued", "Order issued", NotificationDeliveryStatus.PENDING,
                0, now, null, null, now);
    }

    private com.ticket.notification.domain.channel.NotificationChannelMessage message(String recipient) {
        return new com.ticket.notification.domain.channel.NotificationChannelMessage(1L, "TICKET_ISSUED:ORD-1",
                7L, DeliveryChannel.EMAIL, recipient, "Ticket issued", "Order issued");
    }

    private String uniqueEmail() {
        return "buyer-" + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
    }

    private boolean mailHogContains(String email, String subject) {
        try {
            String body = request("GET", mailhogApi + "/api/v2/messages?limit=100", null).body();
            return body.contains(email) && body.contains(subject);
        } catch (Exception e) {
            return false;
        }
    }

    private static HttpResponse<String> request(String method, String url, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5));
        if (body != null) {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(body));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private void addLatencyToxic(int latencyMs) throws Exception {
        HttpResponse<String> response = request("POST", toxiproxyApi + "/proxies/smtp/toxics",
                "{\"name\":\"smtp-latency\",\"type\":\"latency\",\"stream\":\"downstream\","
                        + "\"attributes\":{\"latency\":" + latencyMs + ",\"jitter\":0}}");
        assertThat(response.statusCode()).as(response.body()).isIn(200, 201);
    }

    private void removeToxic() {
        try {
            request("DELETE", toxiproxyApi + "/proxies/smtp/toxics/smtp-latency", null);
        } catch (Exception ignored) {
            // 测试清理失败不覆盖主断言；Toxiproxy 容器随后会被 Testcontainers 回收
        }
    }

    private static String mailhogAddress() {
        return MAILHOG.getContainerInfo().getNetworkSettings().getNetworks().values().stream()
                .map(network -> network.getIpAddress())
                .filter(address -> address != null && !address.isBlank())
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("MailHog 容器没有可用网络地址"));
    }

    private static void await(String description, Duration timeout, Check check) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        do {
            if (check.ok()) {
                return;
            }
            Thread.sleep(200);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("等待超时：" + description);
    }

    private interface Check {
        boolean ok();
    }

    private record TestHarness(NotificationDeliveryDispatcher dispatcher, NotificationChannelSender sender)
            implements AutoCloseable {

        @Override
        public void close() {
            dispatcher.close();
            sender.close();
        }
    }

    /**
     * 只实现测试需要的最小 SMTP 对话：EHLO/MAIL FROM 成功，RCPT TO 返回指定响应码。
     * 用来验证 Spring Mail 对真实 4xx/5xx 响应的异常分类，不依赖 Docker 镜像。
     */
    private static final class ScriptedSmtpServer implements AutoCloseable {

        private final ServerSocket serverSocket;

        private final Thread worker;

        private final AtomicBoolean running = new AtomicBoolean(true);

        private ScriptedSmtpServer(String rcptResponse) throws IOException {
            this.serverSocket = new ServerSocket(0);
            this.worker = Thread.ofPlatform().daemon().name("scripted-smtp-").start(() -> serve(rcptResponse));
        }

        private int port() {
            return serverSocket.getLocalPort();
        }

        private void serve(String rcptResponse) {
            while (running.get()) {
                try (Socket socket = serverSocket.accept()) {
                    handle(socket, rcptResponse);
                } catch (IOException e) {
                    if (running.get()) {
                        // 关闭阶段 accept 抛异常属正常退出路径
                        return;
                    }
                }
            }
        }

        private void handle(Socket socket, String rcptResponse) throws IOException {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                 BufferedWriter writer = new BufferedWriter(
                         new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {
                write(writer, "220 localhost ESMTP test");
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("EHLO") || line.startsWith("HELO")) {
                        write(writer, "250-localhost");
                        write(writer, "250 OK");
                    } else if (line.startsWith("MAIL FROM")) {
                        write(writer, "250 OK");
                    } else if (line.startsWith("RCPT TO")) {
                        write(writer, rcptResponse);
                    } else if (line.startsWith("QUIT")) {
                        write(writer, "221 Bye");
                        return;
                    } else {
                        write(writer, "250 OK");
                    }
                }
            }
        }

        private void write(BufferedWriter writer, String line) throws IOException {
            writer.write(line);
            writer.write("\r\n");
            writer.flush();
        }

        @Override
        public void close() throws Exception {
            running.set(false);
            serverSocket.close();
            worker.join(Duration.ofSeconds(3).toMillis());
        }
    }

    private static final class EmptyPreferenceRepository implements NotificationPreferenceRepository {

        @Override
        public Optional<NotificationPreference> findByUserId(Long userId) {
            return Optional.empty();
        }

        @Override
        public void upsert(NotificationPreference preference) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class EmptyAuditRepository implements NotificationAuditRepository {

        @Override
        public void insert(NotificationAudit audit) {
        }

        @Override
        public PageResult<NotificationAudit> page(int page, int size, NotificationAuditAction action,
                                                  NotificationAuditResult result, Long operatorId) {
            return PageResult.of(List.of(), 0, page, size);
        }

        @Override
        public long countBefore(LocalDateTime cutoff) {
            return 0;
        }

        @Override
        public long deleteBefore(LocalDateTime cutoff) {
            return 0;
        }
    }

    private static final class InMemoryDeliveryRepository implements NotificationDeliveryRepository {

        private final List<NotificationDelivery> events = new ArrayList<>();

        private final List<String> updatedRecipients = new CopyOnWriteArrayList<>();

        @Override
        public void insert(NotificationDelivery delivery) {
            events.add(delivery);
        }

        @Override
        public List<NotificationDelivery> findDue(LocalDateTime now, int limit) {
            return events.stream()
                    .filter(delivery -> delivery.status() == NotificationDeliveryStatus.PENDING)
                    .toList();
        }

        @Override
        public boolean claim(Long id, String token, LocalDateTime now, LocalDateTime claimUntil) {
            return events.stream().anyMatch(delivery -> delivery.id().equals(id)
                    && delivery.status() == NotificationDeliveryStatus.PENDING);
        }

        @Override
        public boolean updateRecipient(Long id, String token, String recipient) {
            updatedRecipients.add(recipient);
            replace(id, recipient, null, null, null);
            return true;
        }

        @Override
        public void markSent(Long id, String token, int attempts, LocalDateTime sentAt) {
            replace(id, null, NotificationDeliveryStatus.SENT, attempts, null);
        }

        @Override
        public void markRetry(Long id, String token, int attempts, LocalDateTime nextRetryAt, String lastError) {
            replace(id, null, NotificationDeliveryStatus.PENDING, attempts, lastError);
        }

        @Override
        public void markFailed(Long id, String token, int attempts, String lastError) {
            replace(id, null, NotificationDeliveryStatus.FAILED, attempts, lastError);
        }

        @Override
        public void markCancelled(Long id, String token, String reason) {
            replace(id, null, NotificationDeliveryStatus.CANCELLED, 0, reason);
        }

        @Override
        public PageResult<NotificationDelivery> pageFailed(int page, int size) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<NotificationDelivery> findById(Long id) {
            return events.stream().filter(delivery -> delivery.id().equals(id)).findFirst();
        }

        @Override
        public boolean retryFailed(Long id, LocalDateTime now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public long countByStatus(NotificationDeliveryStatus status) {
            return 0;
        }

        @Override
        public long countExpired(NotificationDeliveryStatus status, LocalDateTime cutoff) {
            return 0;
        }

        @Override
        public long deleteExpired(NotificationDeliveryStatus status, LocalDateTime cutoff) {
            return 0;
        }

        private void replace(Long id, String recipient, NotificationDeliveryStatus status, Integer attempts,
                             String lastError) {
            for (int i = 0; i < events.size(); i++) {
                NotificationDelivery delivery = events.get(i);
                if (!delivery.id().equals(id)) {
                    continue;
                }
                events.set(i, new NotificationDelivery(delivery.id(), delivery.notificationId(),
                        delivery.eventId(), delivery.userId(), delivery.channel(),
                        recipient == null ? delivery.recipient() : recipient,
                        delivery.title(), delivery.content(),
                        status == null ? delivery.status() : status,
                        attempts == null ? delivery.attempts() : attempts,
                        delivery.nextRetryAt(), lastError == null ? delivery.lastError() : lastError,
                        delivery.sentAt(), delivery.createTime()));
            }
        }
    }
}
