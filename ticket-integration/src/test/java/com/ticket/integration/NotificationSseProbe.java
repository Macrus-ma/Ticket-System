package com.ticket.integration;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 集成测试用 SSE 探针：保持连接并顺序读取 unread 事件。
 * 读取放在独立线程，超时后关闭流，避免测试因服务端不推送而永久阻塞。
 */
final class NotificationSseProbe implements AutoCloseable {

    private final HttpResponse<InputStream> response;
    private final BufferedReader reader;
    private final ExecutorService readerExecutor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "notification-sse-probe");
        thread.setDaemon(true);
        return thread;
    });

    private NotificationSseProbe(HttpResponse<InputStream> response) {
        this.response = response;
        this.reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));
    }

    static NotificationSseProbe open(String gatewayUrl, String token) throws IOException, InterruptedException {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(gatewayUrl + "/api/notification/notifications/stream")).
                header("Authorization", "Bearer " + token).
                header("Accept", "text/event-stream").
                timeout(Duration.ofMinutes(5)).
                GET().
                build();
        HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200) {
            response.body().close();
            throw new IllegalStateException("SSE 握手失败：HTTP " + response.statusCode());
        }
        return new NotificationSseProbe(response);
    }

    String nextUnread(long timeoutSeconds) throws Exception {
        Future<String> future = readerExecutor.submit(this::readUnread);
        try {
            return future.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new AssertionError("等待 SSE unread 事件超时", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Exception cause) {
                throw cause;
            }
            throw e;
        }
    }

    private String readUnread() throws IOException {
        String eventName = null;
        StringBuilder data = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.isEmpty()) {
                if ("unread".equals(eventName)) {
                    return data.toString();
                }
                eventName = null;
                data.setLength(0);
                continue;
            }
            if (line.startsWith(":")) {
                continue;
            }
            if (line.startsWith("event:")) {
                eventName = line.substring(6).trim();
            } else if (line.startsWith("data:")) {
                data.append(line.substring(5).trim());
            }
        }
        throw new IOException("SSE 流已关闭");
    }

    @Override
    public void close() {
        readerExecutor.shutdownNow();
        try {
            response.body().close();
        } catch (IOException ignored) {
            // 测试清理阶段的关闭失败不改变断言结果
        }
    }
}
