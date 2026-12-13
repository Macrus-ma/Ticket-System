import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Ticket-System 零依赖压测器：单文件、只依赖 JDK 21+ 标准库，可直接
 * {@code java tools/loadtest/LoadTest.java --help} 运行。
 *
 * <p>设计要点：</p>
 * <ul>
 *     <li><b>为什么用虚拟线程</b>：压测客户端的主要成本是等网络 IO。虚拟线程在每个请求上阻塞等待，
 *         不需要为并发数预先开同样多的平台线程，也不会像异步回调那样把一次请求拆散到多个回调里，
 *         这样“一次请求 = 一段连续代码”，采样延迟更接近真实调用方看到的延迟。</li>
 *     <li><b>为什么统计 p50/p95/p99 而不是只看平均值</b>：平均延迟会被大量快请求稀释，掩盖长尾。
 *         p99 表示“1% 的请求比它更慢”，是容量规划与超时配置的依据；p95 用来观察整体劣化。</li>
 *     <li><b>为什么按 HTTP 状态码 + 业务 code 双维度分类</b>：这个项目业务失败多数返回 HTTP 200 +
 *         {@code code != 0}（见 GlobalExceptionHandler），只看 HTTP 状态会把“余票不足/重复提交”
 *         误判成成功；而网关限流直接返回 HTTP 429（body 里 code=42900），只看业务 code 又会漏掉它。
 *         两个维度都记录，才能区分“系统坏了”和“业务按预期拒绝”。</li>
 *     <li><b>为什么成功口径是 HTTP 200 且 code==0</b>：与 API 契约一致，避免把限流/库存不足算成成功，
 *         从而让成功率在故障演练时能真实下跌，而不是被“有响应就算成功”掩盖。</li>
 *     <li><b>为什么错误样例只留 10 条</b>：故障时错误可能几十万条，全量保留既吃内存也没人看；
 *         保留前 10 条不同现场足以定位第一现场，完整分布看分类计数即可。</li>
 * </ul>
 *
 * <p>内置场景（与真实接口对齐，参数见 {@code --help}）：</p>
 * <ul>
 *     <li>{@code read-programs}：GET /api/program/programs?page=1&size=10（随机翻页/关键词），
 *         校验 HTTP 200 且 code==0；</li>
 *     <li>{@code order-create}：POST /api/order/orders，body 结构见 buildOrderRequest，
 *         每次请求生成新的 clientToken（幂等键按“每次下单”独立，重试幂等需另测）；</li>
 *     <li>{@code mixed}：按 --read-ratio（默认 80%）混合读与下单。</li>
 * </ul>
 *
 * <p>退出码：0 判定通过；1 判定不通过；2 参数错误；3 预检失败（网关不可达/票档解析失败）；
 * 4 JSON 写入失败。参数与错误提示全部为中文，方便直接贴到文档/工单里。</p>
 */
public final class LoadTest {

    /** 判定阈值：成功率 ≥ 99% 视为通过（与 docs/performance.md 保持一致）。 */
    private static final double PASS_THRESHOLD = 0.99;

    /** 读场景随机关键词，覆盖“空关键词/中文关键词”两种 URL 编码路径。 */
    private static final String[] READ_KEYWORDS = {"", "演唱会", "话剧", "音乐节", "儿童剧"};

    private static final String SCENARIO_READ = "read-programs";
    private static final String SCENARIO_ORDER = "order-create";
    private static final String SCENARIO_MIXED = "mixed";

    private static final List<String> KNOWN_OPTIONS = List.of(
            "base-url", "scenario", "token", "program-id", "category-id", "ticket-user-ids",
            "concurrency", "duration-seconds", "ramp-seconds", "timeout-ms", "output-json",
            "read-ratio", "show-time-id", "users-file", "settlement-timeout-ms");

    /** 业务上可预期的“受控失败”，只用于在结论处给出提示，不影响成功率判定口径。 */
    private static final List<Integer> EXPECTED_BUSINESS_CODES = List.of(40900, 40901, 40903, 42900);

    private static final Pattern CODE_PATTERN = Pattern.compile("\"code\"\\s*:\\s*(-?\\d+)");
    private static final Pattern MESSAGE_PATTERN =
            Pattern.compile("\"message\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern ID_AFTER_DATA_PATTERN =
            Pattern.compile("\"data\"\\s*:\\s*\\[.*?\"id\"\\s*:\\s*(\\d+)", Pattern.DOTALL);

    private static final Pattern ORDER_NUMBER = Pattern.compile("\"orderNumber\"\\s*:\\s*\"([0-9]+)\"");
    private static final Pattern PENDING = Pattern.compile("\"pending\"\\s*:\\s*true");
    private static final Pattern JWT_SUBJECT = Pattern.compile("\"sub\"\\s*:\\s*\"([0-9]+)\"");
    private static final Pattern ORDER_FAILURE = Pattern.compile("\"failureCode\"\\s*:\\s*[1-9][0-9]*");

    private LoadTest() {
    }

    public static void main(String[] args) {
        forceUtf8Console();
        if (args.length == 0) {
            printUsage();
            return;
        }
        for (String arg : args) {
            if ("--help".equals(arg) || "-h".equals(arg) || "help".equals(arg)) {
                printUsage();
                return;
            }
        }

        Config config;
        try {
            config = parseConfig(args);
        } catch (IllegalArgumentException e) {
            System.err.println("[参数错误] " + e.getMessage());
            System.err.println("提示：运行 `java tools/loadtest/LoadTest.java --help` 查看全部参数与示例。");
            System.exit(2);
            return;
        }

        System.out.println("== Ticket-System 零依赖压测器 ==");
        System.out.println("[配置] " + config.describe());

        ExecutorService httpExecutor = Executors.newVirtualThreadPerTaskExecutor();
        HttpClient client = HttpClient.newBuilder().
                connectTimeout(Duration.ofMillis(config.timeoutMillis())).
                version(HttpClient.Version.HTTP_1_1).
                executor(httpExecutor).
                followRedirects(HttpClient.Redirect.NORMAL).
                build();

        try {
            if (!preflight(config, client)) {
                System.exit(3);
                return;
            }

            Config effective = config;
            if (needsOrder(config) && config.categoryId() <= 0) {
                long discovered = discoverCategoryId(config, client);
                if (discovered <= 0) {
                    System.exit(3);
                    return;
                }
                effective = config.withCategoryId(discovered);
                System.out.println("[预检] 未指定 --category-id，已自动解析票档ID=" + discovered);
            }

            Report report = run(effective, client);
            printReport(report);

            if (effective.outputJson() != null) {
                if (!writeJson(report, effective)) {
                    System.exit(4);
                    return;
                }
            }

            System.exit(report.passed() ? 0 : 1);
        } finally {
            httpExecutor.close();
        }
    }

    // ------------------------------------------------------------------
    // 参数解析
    // ------------------------------------------------------------------

    private static Config parseConfig(String[] args) {
        Map<String, String> raw = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (!arg.startsWith("--")) {
                throw new IllegalArgumentException("无法识别的参数：" + arg + "（所有参数必须以 -- 开头）");
            }
            String key;
            String value;
            int eq = arg.indexOf('=');
            if (eq > 2) {
                key = arg.substring(2, eq);
                value = arg.substring(eq + 1);
            } else {
                key = arg.substring(2);
                if (i + 1 >= args.length) {
                    throw new IllegalArgumentException("参数 --" + key + " 缺少取值");
                }
                value = args[++i];
            }
            if (!KNOWN_OPTIONS.contains(key)) {
                throw new IllegalArgumentException("未知参数 --" + key + "，可用 --help 查看全部参数");
            }
            raw.put(key, value);
        }

        String baseUrl = raw.getOrDefault("base-url", "http://localhost:8080").trim();
        if (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        validateBaseUrl(baseUrl);

        String scenario = raw.getOrDefault("scenario", SCENARIO_READ).trim();
        if (!SCENARIO_READ.equals(scenario) && !SCENARIO_ORDER.equals(scenario) && !SCENARIO_MIXED.equals(scenario)) {
            throw new IllegalArgumentException("--scenario 只能是 " + SCENARIO_READ + " / "
                    + SCENARIO_ORDER + " / " + SCENARIO_MIXED + "，当前值：" + scenario);
        }

        String token = blankToNull(raw.get("token"));
        List<Buyer> buyers = loadBuyers(raw.get("users-file"));
        long showTimeId = parseLong(raw, "show-time-id", 0L);
        int settlementTimeoutMs = parseInt(raw, "settlement-timeout-ms", 0);
        if (showTimeId < 0 || settlementTimeoutMs < 0 || settlementTimeoutMs > 120_000) {
            throw new IllegalArgumentException("场次 ID 不能为负数，建单采样超时范围为 0~120000ms");
        }
        long programId = parseLong(raw, "program-id", 1001L);
        if (programId <= 0) {
            throw new IllegalArgumentException("--program-id 必须是正整数，当前值：" + programId);
        }
        long categoryId = parseLong(raw, "category-id", 0L);
        if (categoryId < 0) {
            throw new IllegalArgumentException("--category-id 不能为负数；传 0 表示启动时自动从票档接口解析");
        }

        List<Long> ticketUserIds = parseIdList(raw.get("ticket-user-ids"));
        int concurrency = parseInt(raw, "concurrency", 20);
        if (concurrency < 1 || concurrency > 2000) {
            throw new IllegalArgumentException("--concurrency 必须在 1~2000 之间，当前值：" + concurrency);
        }
        int durationSeconds = parseInt(raw, "duration-seconds", 30);
        if (durationSeconds < 1 || durationSeconds > 86400) {
            throw new IllegalArgumentException("--duration-seconds 必须在 1~86400 之间，当前值：" + durationSeconds);
        }
        int rampSeconds = parseInt(raw, "ramp-seconds", 0);
        if (rampSeconds < 0) {
            throw new IllegalArgumentException("--ramp-seconds 不能为负数，当前值：" + rampSeconds);
        }
        if (rampSeconds >= durationSeconds) {
            throw new IllegalArgumentException("--ramp-seconds 必须小于 --duration-seconds（爬坡时间包含在总时长内）");
        }
        int timeoutMillis = parseInt(raw, "timeout-ms", 3000);
        if (timeoutMillis < 100 || timeoutMillis > 600_000) {
            throw new IllegalArgumentException("--timeout-ms 必须在 100~600000 之间，当前值：" + timeoutMillis);
        }
        int readRatioPercent = parseInt(raw, "read-ratio", 80);
        if (readRatioPercent < 0 || readRatioPercent > 100) {
            throw new IllegalArgumentException("--read-ratio 必须在 0~100 之间，当前值：" + readRatioPercent);
        }

        Config config = new Config(baseUrl, scenario, token, programId, categoryId, ticketUserIds,
                concurrency, durationSeconds, rampSeconds, timeoutMillis,
                blankToNull(raw.get("output-json")), readRatioPercent, showTimeId, buyers, settlementTimeoutMs);

        if (!buyers.isEmpty() && (token != null || !ticketUserIds.isEmpty())) {
            throw new IllegalArgumentException("--users-file 与 --token、--ticket-user-ids 不能混用");
        }
        if (!buyers.isEmpty() && concurrency > buyers.size()) {
            throw new IllegalArgumentException("--concurrency 不能超过独立账号数 " + buyers.size());
        }
        if (needsOrder(config) && buyers.isEmpty()) {
            if (token == null) {
                throw new IllegalArgumentException("--scenario " + scenario
                        + " 需要登录态：请传 --token <JWT>（获取方式见 tools/README.md）");
            }
            if (ticketUserIds.isEmpty()) {
                throw new IllegalArgumentException("--scenario " + scenario
                        + " 需要 --ticket-user-ids <购票人ID,...>；quantity 固定为 1，实际只使用第一个ID");
            }
            if (ticketUserIds.size() > 1) {
                System.out.println("[提示] quantity 固定为 1，--ticket-user-ids 给了 "
                        + ticketUserIds.size() + " 个，仅使用第一个：" + ticketUserIds.get(0));
            }
        }
        return config;
    }

    private static List<Buyer> loadBuyers(String file) {
        if (blankToNull(file) == null) {
            return List.of();
        }
        try {
            List<Buyer> buyers = new ArrayList<>();
            Set<String> subjects = new HashSet<>();
            Set<Long> ticketUsers = new HashSet<>();
            for (String line : Files.readAllLines(Path.of(file), StandardCharsets.UTF_8)) {
                if (line.isBlank()) {
                    continue;
                }
                String[] fields = line.split(",", -1);
                if (fields.length != 2 || fields[0].isBlank() || !fields[1].trim().matches("[1-9][0-9]*")) {
                    throw new IllegalArgumentException("压测账号文件每行必须为 JWT,购票人ID");
                }
                String token = fields[0].trim();
                long ticketUser = Long.parseLong(fields[1].trim());
                if (!subjects.add(buyerSubject(token)) || !ticketUsers.add(ticketUser)) {
                    throw new IllegalArgumentException("压测账号文件含重复账号或购票人");
                }
                buyers.add(new Buyer(token, ticketUser));
            }
            if (buyers.isEmpty()) {
                throw new IllegalArgumentException("压测账号文件为空");
            }
            return List.copyOf(buyers);
        } catch (IOException e) {
            throw new IllegalArgumentException("无法读取压测账号文件", e);
        }
    }

    private static String buyerSubject(String token) {
        String[] parts = token.split("\\.", -1);
        if (parts.length == 3) {
            try {
                String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
                Matcher subject = JWT_SUBJECT.matcher(payload);
                if (subject.find()) {
                    return subject.group(1);
                }
            } catch (IllegalArgumentException ignored) {
                // 账号文件错误统一报告，避免 Base64 异常输出令牌片段。
            }
        }
        throw new IllegalArgumentException("压测账号文件中的 JWT 缺少有效用户 ID");
    }

    private static void validateBaseUrl(String baseUrl) {
        if (baseUrl.isBlank()) {
            throw new IllegalArgumentException("--base-url 不能为空");
        }
        URI uri;
        try {
            uri = URI.create(baseUrl);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("--base-url 不是合法 URL：" + baseUrl);
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException("--base-url 只支持 http/https，当前值：" + baseUrl);
        }
        if (uri.getHost() == null) {
            throw new IllegalArgumentException("--base-url 缺少主机名，当前值：" + baseUrl);
        }
    }

    private static int parseInt(Map<String, String> raw, String key, int defaultValue) {
        String value = blankToNull(raw.get(key));
        if (value == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("--" + key + " 必须是整数，当前值：" + value);
        }
    }

    private static long parseLong(Map<String, String> raw, String key, long defaultValue) {
        String value = blankToNull(raw.get(key));
        if (value == null) {
            return defaultValue;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("--" + key + " 必须是整数，当前值：" + value);
        }
    }

    private static List<Long> parseIdList(String value) {
        List<Long> ids = new ArrayList<>();
        String text = blankToNull(value);
        if (text == null) {
            return ids;
        }
        for (String part : text.split(",")) {
            String item = part.trim();
            if (item.isEmpty()) {
                continue;
            }
            try {
                long id = Long.parseLong(item);
                if (id <= 0) {
                    throw new IllegalArgumentException("--ticket-user-ids 中的ID必须为正整数，当前值：" + item);
                }
                ids.add(id);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("--ticket-user-ids 必须是逗号分隔的整数，无法解析：" + item);
            }
        }
        return ids;
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean needsOrder(Config config) {
        if (SCENARIO_ORDER.equals(config.scenario())) {
            return true;
        }
        return SCENARIO_MIXED.equals(config.scenario()) && config.readRatioPercent() < 100;
    }

    // ------------------------------------------------------------------
    // 预检
    // ------------------------------------------------------------------

    private static boolean preflight(Config config, HttpClient client) {
        String url = config.baseUrl() + "/api/program/programs?page=1&size=1";
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).
                timeout(Duration.ofMillis(config.timeoutMillis())).
                header("Accept", "application/json").
                GET().
                build();
        try {
            HttpResponse<String> response = client.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                System.err.println("[预检失败] 网关返回 HTTP " + response.statusCode()
                        + "：" + truncate(response.body(), 200));
                System.err.println("可能原因：网关已启动但 program-service 未就绪（Eureka 未注册/端口未起）。");
                System.err.println("排查：浏览器或 curl 访问 " + url + "，确认返回 {\"code\":0,...}");
                return false;
            }
            System.out.println("[预检] 网关可用：" + url + " -> HTTP 200");
            return true;
        } catch (HttpTimeoutException e) {
            System.err.println("[预检失败] 连接 " + config.baseUrl() + " 超时（" + config.timeoutMillis() + "ms）");
            printStartupHint();
            return false;
        } catch (IOException e) {
            System.err.println("[预检失败] 无法连接 " + config.baseUrl() + "：" + e);
            printStartupHint();
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("[预检失败] 预检请求被中断");
            return false;
        }
    }

    private static void printStartupHint() {
        System.err.println("请确认：1) eureka + gateway + program/order/pay 服务已启动；"
                + "2) 端口 8080 可访问；3) Docker 方式执行 `docker compose -f docker/docker-compose.yml ps` 确认 gateway 为 running。");
    }

    /**
     * 从票档接口自动解析 categoryId，避免必须手工抄一个雪花 ID。
     * 只在下单场景且用户没显式给 --category-id 时调用。
     */
    private static long discoverCategoryId(Config config, HttpClient client) {
        String url = config.baseUrl() + "/api/program/programs/" + config.programId() + "/categories"
                + (config.showTimeId() > 0 ? "?showTimeId=" + config.showTimeId() : "");
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).
                timeout(Duration.ofMillis(config.timeoutMillis())).
                header("Accept", "application/json").
                GET().
                build();
        try {
            HttpResponse<String> response = client.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                System.err.println("[预检失败] 查询票档失败 HTTP " + response.statusCode()
                        + "：" + truncate(response.body(), 200));
                System.err.println("请用 --program-id/--category-id 显式指定存在的节目与票档，或先确认节目 " + config.programId() + " 已上架。");
                return -1;
            }
            Matcher matcher = ID_AFTER_DATA_PATTERN.matcher(response.body());
            if (matcher.find()) {
                return Long.parseLong(matcher.group(1));
            }
            System.err.println("[预检失败] 票档接口返回成功但没解析到票档ID，请显式传 --category-id");
            System.err.println("响应片段：" + truncate(response.body(), 300));
            return -1;
        } catch (HttpTimeoutException e) {
            System.err.println("[预检失败] 查询票档超时（" + config.timeoutMillis() + "ms）");
            return -1;
        } catch (IOException e) {
            System.err.println("[预检失败] 查询票档失败：" + e);
            return -1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("[预检失败] 查询票档被中断");
            return -1;
        }
    }

    // ------------------------------------------------------------------
    // 压测执行
    // ------------------------------------------------------------------

    private static Report run(Config config, HttpClient client) {
        Stats stats = new Stats();
        List<LatencyRecorder> recorders = new ArrayList<>(config.concurrency());
        List<Thread> workers = new ArrayList<>(config.concurrency());
        SettlementTracker settlement = new SettlementTracker(config, client);

        long startMillis = System.currentTimeMillis();
        long deadlineMillis = startMillis + config.durationSeconds() * 1000L;

        System.out.println();
        System.out.println("[开始] 并发=" + config.concurrency()
                + "，总时长=" + config.durationSeconds() + "s（含爬坡 " + config.rampSeconds() + "s）"
                + "，场景=" + config.scenario()
                + (SCENARIO_MIXED.equals(config.scenario())
                ? "（读 " + config.readRatioPercent() + "% / 下单 " + (100 - config.readRatioPercent()) + "%）" : ""));
        System.out.println("[开始] 请求超时=" + config.timeoutMillis() + "ms，正在压测，请稍候...");

        for (int i = 0; i < config.concurrency(); i++) {
            int workerIndex = i;
            LatencyRecorder recorder = new LatencyRecorder();
            recorders.add(recorder);
            Thread worker = Thread.ofVirtual().name("loadtest-" + i).start(
                    () -> runWorker(workerIndex, config, client, stats, recorder, settlement, startMillis, deadlineMillis));
            workers.add(worker);
        }
        for (Thread worker : workers) {
            try {
                worker.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                System.err.println("[警告] 压测主线程被中断，提前结束");
                break;
            }
        }

        long endMillis = System.currentTimeMillis();
        long elapsedMillis = Math.max(1L, endMillis - startMillis);
        Settlement settled = settlement.finish();
        long[] latencies = mergeAndSort(recorders);

        long total = stats.total.sum();
        long success = stats.success.sum();
        long failure = total - success;
        double successRate = total == 0 ? 0.0 : (double) success / total;
        double qps = total * 1000.0 / elapsedMillis;
        double successQps = success * 1000.0 / elapsedMillis;

        long avgNanos = 0L;
        if (latencies.length > 0) {
            long sum = 0L;
            for (long value : latencies) {
                sum += value;
            }
            avgNanos = sum / latencies.length;
        }
        long p50 = percentile(latencies, 50);
        long p95 = percentile(latencies, 95);
        long p99 = percentile(latencies, 99);
        long max = latencies.length == 0 ? 0L : latencies[latencies.length - 1];

        boolean passed = total > 0 && successRate >= PASS_THRESHOLD;

        return new Report(
                config,
                LocalDateTime.now(),
                startMillis,
                total,
                success,
                failure,
                elapsedMillis,
                successRate,
                qps,
                successQps,
                nanosToMillis(avgNanos),
                nanosToMillis(p50),
                nanosToMillis(p95),
                nanosToMillis(p99),
                nanosToMillis(max),
                stats.httpStatusCountsSnapshot(),
                stats.businessCodeCountsSnapshot(),
                stats.failureCategoriesSnapshot(),
                stats.scenarioCountsSnapshot(),
                stats.successesByScenarioSnapshot(),
                stats.errorSamplesSnapshot(),
                settled,
                passed,
                PASS_THRESHOLD
        );
    }

    private static void runWorker(int workerIndex, Config config, HttpClient client, Stats stats,
                                  LatencyRecorder recorder, SettlementTracker settlement,
                                  long startMillis, long deadlineMillis) {
        // 爬坡：把并发连接按时间摊开，避免一开始同时压满导致启动阶段数据失真
        long rampDelayMillis = config.concurrency() <= 1
                ? 0L
                : config.rampSeconds() * 1000L * workerIndex / config.concurrency();
        long workerStart = startMillis + rampDelayMillis;
        long now = System.currentTimeMillis();
        if (workerStart > now) {
            try {
                Thread.sleep(workerStart - now);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        Buyer buyer = config.buyers().isEmpty() ? new Buyer(config.token(),
                config.ticketUserIds().isEmpty() ? 0L : config.ticketUserIds().getFirst())
                : config.buyers().get(workerIndex);
        while (System.currentTimeMillis() < deadlineMillis) {
            String scenarioName = pickScenario(config);
            executeOne(scenarioName, config, client, stats, recorder, buyer, settlement);
        }
    }

    private static String pickScenario(Config config) {
        if (SCENARIO_READ.equals(config.scenario())) {
            return SCENARIO_READ;
        }
        if (SCENARIO_ORDER.equals(config.scenario())) {
            return SCENARIO_ORDER;
        }
        return ThreadLocalRandom.current().nextInt(100) < config.readRatioPercent()
                ? SCENARIO_READ : SCENARIO_ORDER;
    }

    private static void executeOne(String scenarioName, Config config, HttpClient client,
                                   Stats stats, LatencyRecorder recorder, Buyer buyer, SettlementTracker settlement) {
        HttpRequest request = SCENARIO_READ.equals(scenarioName)
                ? buildReadRequest(config)
                : buildOrderRequest(config, buyer);

        long startNanos = System.nanoTime();
        Outcome outcome;
        String body = null;
        try {
            HttpResponse<String> response = client.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            body = response.body();
            outcome = classify(response.statusCode(), body);
        } catch (HttpTimeoutException e) {
            outcome = Outcome.transport("网络超时（" + config.timeoutMillis() + "ms 未完成）",
                    "请求超时：" + e.getMessage());
        } catch (IOException e) {
            outcome = Outcome.transport("连接异常（" + e.getClass().getSimpleName() + "）",
                    String.valueOf(e.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            outcome = Outcome.transport("请求被中断", "线程被中断");
        } catch (RuntimeException e) {
            outcome = Outcome.transport("客户端异常（" + e.getClass().getSimpleName() + "）",
                    String.valueOf(e.getMessage()));
        }
        long latencyNanos = System.nanoTime() - startNanos;

        recorder.add(latencyNanos);
        stats.record(outcome, latencyNanos, scenarioName);
        if (SCENARIO_ORDER.equals(scenarioName) && outcome.success()) {
            settlement.track(body, buyer, startNanos, latencyNanos);
        }
    }

    private static HttpRequest buildReadRequest(Config config) {
        int page = ThreadLocalRandom.current().nextInt(1, 6);
        String keyword = READ_KEYWORDS[ThreadLocalRandom.current().nextInt(READ_KEYWORDS.length)];
        StringBuilder url = new StringBuilder(config.baseUrl()).
                append("/api/program/programs?page=").append(page).append("&size=10");
        if (!keyword.isEmpty()) {
            url.append("&keyword=").append(URLEncoder.encode(keyword, StandardCharsets.UTF_8));
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url.toString())).
                timeout(Duration.ofMillis(config.timeoutMillis())).
                header("Accept", "application/json").
                GET();
        if (config.token() != null) {
            // 读接口在网关白名单里，token 可选；带上可以顺带覆盖“已登录读”的路径
            builder.header("Authorization", "Bearer " + config.token());
        }
        return builder.build();
    }

    private static HttpRequest buildOrderRequest(Config config, Buyer buyer) {
        // clientToken 是服务端幂等键，每次请求新生成，才能测出“真实下单吞吐”；
        // 若要验证重复提交幂等，应用同一个 clientToken 连发两次，而不是在压测器里复用。
        String clientToken = "lt-" + UUID.randomUUID();
        String body = "{\"programId\":" + config.programId()
                + ",\"categoryId\":" + config.categoryId()
                + (config.showTimeId() > 0 ? ",\"showTimeId\":" + config.showTimeId() : "")
                + ",\"quantity\":1"
                + ",\"ticketUserIds\":[" + buyer.ticketUserId() + "]"
                + ",\"clientToken\":\"" + clientToken + "\""
                + ",\"seatMode\":\"NONE\"}";
        return HttpRequest.newBuilder(URI.create(config.baseUrl() + "/api/order/orders")).
                timeout(Duration.ofMillis(config.timeoutMillis())).
                header("Content-Type", "application/json; charset=utf-8").
                header("Accept", "application/json").
                header("Authorization", "Bearer " + buyer.token()).
                POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).
                build();
    }

    /**
     * 双维度分类：先看 HTTP，再看业务 code。
     * HTTP 200 但 code!=0 是业务失败（如 40903 余票不足），不是成功。
     */
    private static Outcome classify(int httpStatus, String responseBody) {
        String body = responseBody == null ? "" : responseBody;
        int businessCode = extractCode(body);
        if (httpStatus == 200) {
            if (businessCode == 0) {
                return Outcome.ok();
            }
            if (businessCode == Integer.MIN_VALUE) {
                return Outcome.failure(200, Integer.MIN_VALUE, "响应解析失败（缺少 code 字段）", truncate(body, 200));
            }
            return Outcome.failure(200, businessCode,
                    "业务码 " + businessCode + "（" + describeBusinessCode(businessCode) + "）",
                    truncate(extractMessage(body), 160));
        }
        String category;
        if (httpStatus == 429) {
            category = "HTTP 429（网关限流）";
        } else if (httpStatus >= 500) {
            category = "HTTP " + httpStatus + "（服务端错误）";
        } else {
            category = "HTTP " + httpStatus + "（请求被拒绝）";
        }
        return Outcome.failure(httpStatus, businessCode, category, truncate(extractMessage(body), 160));
    }

    private static int extractCode(String body) {
        Matcher matcher = CODE_PATTERN.matcher(body);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : Integer.MIN_VALUE;
    }

    private static String extractMessage(String body) {
        Matcher matcher = MESSAGE_PATTERN.matcher(body);
        if (!matcher.find()) {
            return truncate(body, 160);
        }
        return matcher.group(1).
                replace("\\\"", "\"").
                replace("\\n", " ").
                replace("\\t", " ");
    }

    private static String describeBusinessCode(int code) {
        return switch (code) {
            case 0 -> "成功";
            case 40000, 40001, 40002 -> "参数错误";
            case 40100, 40101 -> "未登录/凭证无效";
            case 40102 -> "账号或密码错误";
            case 40103 -> "账号被禁用";
            case 40300 -> "无权访问";
            case 40400, 40401, 40402, 40403, 40404 -> "资源不存在";
            case 40900 -> "请求冲突";
            case 40901 -> "重复提交";
            case 40902 -> "订单状态不支持";
            case 40903 -> "余票不足";
            case 40904 -> "节目已停售";
            case 42900 -> "请求限流";
            case 50000 -> "业务处理失败";
            case 50001 -> "系统繁忙";
            case 50002 -> "支付处理失败";
            case 50003 -> "退款处理失败";
            case 50300 -> "依赖服务不可用";
            default -> "未知业务码";
        };
    }

    // ------------------------------------------------------------------
    // 结果输出
    // ------------------------------------------------------------------

    private static void printReport(Report report) {
        System.out.println();
        System.out.println("==================== 压测结果 ====================");
        printRow("目标地址", report.config().baseUrl());
        printRow("场景", report.config().scenario());
        printRow("并发 / 时长 / 爬坡", report.config().concurrency() + " / "
                + report.config().durationSeconds() + "s / " + report.config().rampSeconds() + "s");
        printRow("节目ID / 票档ID", report.config().programId() + " / " + report.config().categoryId());
        printRow("场次 / 购票账号数", report.config().showTimeId() + " / " + report.config().buyerCount());
        printRow("总请求数", String.valueOf(report.total()));
        printRow("成功数", String.valueOf(report.success()));
        printRow("失败数", String.valueOf(report.failure()));
        printRow("成功率", formatPercent(report.successRate()));
        printRow("实际耗时", String.format(Locale.ROOT, "%.2fs", report.elapsedMillis() / 1000.0));
        printRow("吞吐 QPS（总）", String.format(Locale.ROOT, "%.2f", report.qps()));
        printRow("吞吐 QPS（成功）", String.format(Locale.ROOT, "%.2f", report.successQps()));
        printRow("延迟 avg / p50", String.format(Locale.ROOT, "%.2f / %.2f ms", report.avgMillis(), report.p50Millis()));
        printRow("延迟 p95 / p99", String.format(Locale.ROOT, "%.2f / %.2f ms", report.p95Millis(), report.p99Millis()));
        printRow("延迟 max", String.format(Locale.ROOT, "%.2f ms", report.maxMillis()));
        if (report.config().settlementTimeoutMs() > 0) {
            Settlement settlement = report.settlement();
            printRow("建单采样（样本/建单/失败/超时）", settlement.sampled() + " / " + settlement.created()
                    + " / " + settlement.failed() + " / " + settlement.timedOut());
            printRow("请求受理 / 确认建单 p95", formatJsonDecimal(settlement.acceptedP95Millis())
                    + " / " + formatJsonDecimal(settlement.p95Millis()) + " ms");
        }

        if (!report.scenarioCounts().isEmpty() && SCENARIO_MIXED.equals(report.config().scenario())) {
            System.out.println();
            System.out.println("[场景请求分布]");
            for (Map.Entry<String, Long> entry : report.scenarioCounts().entrySet()) {
                System.out.println("  " + padRight(entry.getKey(), 24) + " : " + entry.getValue());
            }
        }

        if (!report.httpStatusCounts().isEmpty()) {
            System.out.println();
            System.out.println("[HTTP 状态码分布]");
            for (Map.Entry<Integer, Long> entry : report.httpStatusCounts().entrySet()) {
                System.out.println("  " + padRight(String.valueOf(entry.getKey()), 24) + " : " + entry.getValue());
            }
        }

        System.out.println();
        System.out.println("[业务 code 分布（非 0）]");
        boolean hasNonZeroCode = false;
        for (Map.Entry<Integer, Long> entry : report.businessCodeCounts().entrySet()) {
            if (entry.getKey() == 0) {
                continue;
            }
            hasNonZeroCode = true;
            System.out.println("  " + padRight(entry.getKey() + "（" + describeBusinessCode(entry.getKey()) + "）", 32)
                    + " : " + entry.getValue());
        }
        if (!hasNonZeroCode) {
            System.out.println("  （无）");
        }

        System.out.println();
        System.out.println("[失败分类]");
        if (report.failureCategories().isEmpty()) {
            System.out.println("  （无）");
        } else {
            for (Map.Entry<String, Long> entry : report.failureCategories().entrySet()) {
                System.out.println("  " + padRight(entry.getKey(), 36) + " : " + entry.getValue());
            }
        }

        System.out.println();
        System.out.println("[错误样例（最多 10 条）]");
        if (report.errorSamples().isEmpty()) {
            System.out.println("  （无，所有响应都是 HTTP 200 + code=0）");
        } else {
            int index = 1;
            for (ErrorSample sample : report.errorSamples()) {
                System.out.println("  " + index++ + ") [" + sample.scenario() + "] "
                        + "HTTP " + sample.httpStatus()
                        + (sample.businessCode() == Integer.MIN_VALUE ? "" : " code=" + sample.businessCode())
                        + " " + sample.category()
                        + String.format(Locale.ROOT, " %.1fms", sample.latencyMillis())
                        + " msg=" + sample.message());
            }
        }

        System.out.println();
        if (report.passed()) {
            System.out.println("判定: 通过 —— 成功率 " + formatPercent(report.successRate())
                    + " ≥ 阈值 " + formatPercent(report.passThreshold()) + "（口径：HTTP 200 且 code==0）");
        } else {
            System.out.println("判定: 不通过 —— 成功率 " + formatPercent(report.successRate())
                    + " < 阈值 " + formatPercent(report.passThreshold()) + "（口径：HTTP 200 且 code==0）");
        }
        long expectedFailures = countExpectedBusinessFailures(report.businessCodeCounts());
        if (expectedFailures > 0) {
            System.out.println("提示: 其中 " + expectedFailures
                    + " 次属于可预期的受控失败（余票不足/重复提交/冲突/限流）。"
                    + "压测下单场景请准备足够库存，或把网关限流调大/关闭（GATEWAY_RATE_LIMIT_ENABLED=false）后再判定容量。");
        }
        System.out.println("=================================================");
    }

    private static long countExpectedBusinessFailures(Map<Integer, Long> businessCodeCounts) {
        long sum = 0L;
        for (Integer code : EXPECTED_BUSINESS_CODES) {
            Long count = businessCodeCounts.get(code);
            if (count != null) {
                sum += count;
            }
        }
        return sum;
    }

    private static boolean writeJson(Report report, Config config) {
        String json = buildJson(report);
        Path path = Path.of(config.outputJson());
        try {
            Path parent = path.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(path, json, StandardCharsets.UTF_8);
            System.out.println("[输出] JSON 结果已写入：" + path.toAbsolutePath());
            return true;
        } catch (IOException e) {
            System.err.println("[输出失败] 无法写入 JSON 文件 " + path.toAbsolutePath() + "：" + e);
            System.err.println("请检查目录是否存在写权限，或换一个 --output-json 路径。");
            return false;
        }
    }

    private static String buildJson(Report report) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("{\n");
        sb.append("  \"tool\": \"LoadTest\",\n");
        sb.append("  \"generatedAt\": \"").append(escapeJson(
                report.generatedAt().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME))).append("\",\n");
        sb.append("  \"config\": {\n");
        sb.append("    \"baseUrl\": \"").append(escapeJson(report.config().baseUrl())).append("\",\n");
        sb.append("    \"scenario\": \"").append(escapeJson(report.config().scenario())).append("\",\n");
        sb.append("    \"tokenProvided\": ").append(report.config().buyerCount() > 0).append(",\n");
        sb.append("    \"programId\": ").append(report.config().programId()).append(",\n");
        sb.append("    \"categoryId\": ").append(report.config().categoryId()).append(",\n");
        sb.append("    \"showTimeId\": ").append(report.config().showTimeId()).append(",\n");
        sb.append("    \"buyerCount\": ").append(report.config().buyerCount()).append(",\n");
        sb.append("    \"ticketUserIds\": ").append(toJsonArray(report.config().ticketUserIds())).append(",\n");
        sb.append("    \"concurrency\": ").append(report.config().concurrency()).append(",\n");
        sb.append("    \"durationSeconds\": ").append(report.config().durationSeconds()).append(",\n");
        sb.append("    \"rampSeconds\": ").append(report.config().rampSeconds()).append(",\n");
        sb.append("    \"timeoutMs\": ").append(report.config().timeoutMillis()).append(",\n");
        sb.append("    \"readRatioPercent\": ").append(report.config().readRatioPercent()).append("\n");
        sb.append("  },\n");
        sb.append("  \"result\": {\n");
        sb.append("    \"startedAtEpochMillis\": ").append(report.startedAtEpochMillis()).append(",\n");
        sb.append("    \"totalRequests\": ").append(report.total()).append(",\n");
        sb.append("    \"success\": ").append(report.success()).append(",\n");
        sb.append("    \"failure\": ").append(report.failure()).append(",\n");
        sb.append("    \"successRate\": ").append(formatJsonDecimal(report.successRate())).append(",\n");
        sb.append("    \"elapsedMillis\": ").append(report.elapsedMillis()).append(",\n");
        sb.append("    \"qps\": ").append(formatJsonDecimal(report.qps())).append(",\n");
        sb.append("    \"successQps\": ").append(formatJsonDecimal(report.successQps())).append(",\n");
        sb.append("    \"latencyMs\": {\n");
        sb.append("      \"avg\": ").append(formatJsonDecimal(report.avgMillis())).append(",\n");
        sb.append("      \"p50\": ").append(formatJsonDecimal(report.p50Millis())).append(",\n");
        sb.append("      \"p95\": ").append(formatJsonDecimal(report.p95Millis())).append(",\n");
        sb.append("      \"p99\": ").append(formatJsonDecimal(report.p99Millis())).append(",\n");
        sb.append("      \"max\": ").append(formatJsonDecimal(report.maxMillis())).append("\n");
        sb.append("    },\n");
        Settlement settlement = report.settlement();
        sb.append("    \"settlement\": {\"sampled\":").append(settlement.sampled()).
                append(",\"created\":").append(settlement.created()).
                append(",\"failed\":").append(settlement.failed()).
                append(",\"timedOut\":").append(settlement.timedOut()).
                append(",\"acceptedP95Millis\":").append(formatJsonDecimal(settlement.acceptedP95Millis())).
                append(",\"p95Millis\":").append(formatJsonDecimal(settlement.p95Millis())).append("},\n");
        sb.append("    \"httpStatusCounts\": ").append(toJsonMap(report.httpStatusCounts())).append(",\n");
        sb.append("    \"businessCodeCounts\": ").append(toJsonMap(report.businessCodeCounts())).append(",\n");
        sb.append("    \"failureCategories\": ").append(toJsonMap(report.failureCategories())).append(",\n");
        sb.append("    \"scenarioCounts\": ").append(toJsonMap(report.scenarioCounts())).append(",\n");
        sb.append("    \"successesByScenario\": ").append(toJsonMap(report.successesByScenario())).append(",\n");
        sb.append("    \"errorSamples\": [");
        int index = 0;
        for (ErrorSample sample : report.errorSamples()) {
            sb.append(index++ == 0 ? "\n" : ",\n");
            sb.append("      {\"scenario\": \"").append(escapeJson(sample.scenario())).append("\", ");
            sb.append("\"httpStatus\": ").append(sample.httpStatus()).append(", ");
            sb.append("\"businessCode\": ");
            if (sample.businessCode() == Integer.MIN_VALUE) {
                sb.append("null");
            } else {
                sb.append(sample.businessCode());
            }
            sb.append(", \"category\": \"").append(escapeJson(sample.category())).append("\", ");
            sb.append("\"message\": \"").append(escapeJson(sample.message())).append("\", ");
            sb.append("\"latencyMs\": ").append(formatJsonDecimal(sample.latencyMillis())).append("}");
        }
        sb.append(report.errorSamples().isEmpty() ? "]\n" : "\n    ]\n");
        sb.append("  },\n");
        sb.append("  \"verdict\": {\n");
        sb.append("    \"passed\": ").append(report.passed()).append(",\n");
        sb.append("    \"criterion\": \"successRate >= 0.99, 其中 success = HTTP 200 且 code==0\",\n");
        sb.append("    \"threshold\": ").append(formatJsonDecimal(report.passThreshold())).append("\n");
        sb.append("  }\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static String toJsonArray(List<Long> values) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(values.get(i));
        }
        return sb.append(']').toString();
    }

    private static String toJsonMap(Map<?, Long> map) {
        StringBuilder sb = new StringBuilder("{");
        int index = 0;
        for (Map.Entry<?, Long> entry : map.entrySet()) {
            if (index++ > 0) {
                sb.append(", ");
            }
            sb.append('"').append(escapeJson(String.valueOf(entry.getKey()))).append("\": ").
                    append(entry.getValue());
        }
        return sb.append('}').toString();
    }

    private static String escapeJson(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length() + 8);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    private static String formatJsonDecimal(double value) {
        return String.format(Locale.ROOT, "%.4f", value);
    }

    private static String formatPercent(double ratio) {
        return String.format(Locale.ROOT, "%.2f%%", ratio * 100.0);
    }

    /** 中文/英文混排时按显示宽度补空格，让控制台表格大致对齐（CJK 字符占两列）。 */
    private static void printRow(String label, String value) {
        System.out.println("  " + padRight(label, 22) + ": " + value);
    }

    private static String padRight(String text, int width) {
        int current = displayWidth(text);
        if (current >= width) {
            return text;
        }
        return text + " ".repeat(width - current);
    }

    private static int displayWidth(String text) {
        int width = 0;
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            i += Character.charCount(codePoint);
            width += isWideCodePoint(codePoint) ? 2 : 1;
        }
        return width;
    }

    private static boolean isWideCodePoint(int codePoint) {
        return (codePoint >= 0x1100 && codePoint <= 0x115F)
                || (codePoint >= 0x2E80 && codePoint <= 0xA4CF)
                || (codePoint >= 0xAC00 && codePoint <= 0xD7A3)
                || (codePoint >= 0xF900 && codePoint <= 0xFAFF)
                || (codePoint >= 0xFE30 && codePoint <= 0xFE4F)
                || (codePoint >= 0xFF00 && codePoint <= 0xFF60)
                || (codePoint >= 0xFFE0 && codePoint <= 0xFFE6);
    }

    private static String truncate(String text, int maxLength) {
        if (text == null) {
            return "";
        }
        String singleLine = text.replace('\n', ' ').replace('\r', ' ');
        return singleLine.length() <= maxLength ? singleLine : singleLine.substring(0, maxLength) + "...";
    }

    // ------------------------------------------------------------------
    // 采样与聚合
    // ------------------------------------------------------------------

    private static long[] mergeAndSort(List<LatencyRecorder> recorders) {
        int totalSize = 0;
        for (LatencyRecorder recorder : recorders) {
            totalSize += recorder.size();
        }
        long[] merged = new long[totalSize];
        int offset = 0;
        for (LatencyRecorder recorder : recorders) {
            System.arraycopy(recorder.values(), 0, merged, offset, recorder.size());
            offset += recorder.size();
        }
        Arrays.sort(merged);
        return merged;
    }

    /**
     * 最近秩法分位数：p99 表示“至少 99% 的请求不慢于该值”。
     * 不用线性插值，是因为压测样本足够多时两者差异可忽略，而最近秩法的语义最好解释。
     */
    private static long percentile(long[] sortedNanos, double percentile) {
        if (sortedNanos.length == 0) {
            return 0L;
        }
        int index = (int) Math.ceil(percentile / 100.0 * sortedNanos.length) - 1;
        if (index < 0) {
            index = 0;
        }
        if (index >= sortedNanos.length) {
            index = sortedNanos.length - 1;
        }
        return sortedNanos[index];
    }

    private static double nanosToMillis(long nanos) {
        return nanos / 1_000_000.0;
    }

    private static final class LatencyRecorder {
        private long[] values = new long[4096];
        private int size;

        void add(long value) {
            if (size == values.length) {
                values = Arrays.copyOf(values, values.length * 2);
            }
            values[size++] = value;
        }

        long[] values() {
            return values;
        }

        int size() {
            return size;
        }
    }

    private static final class Stats {
        private final LongAdder total = new LongAdder();
        private final LongAdder success = new LongAdder();
        private final Map<String, LongAdder> failureCategories = new ConcurrentHashMap<>();
        private final Map<Integer, LongAdder> httpStatusCounts = new ConcurrentHashMap<>();
        private final Map<Integer, LongAdder> businessCodeCounts = new ConcurrentHashMap<>();
        private final Map<String, LongAdder> scenarioCounts = new ConcurrentHashMap<>();
        private final Map<String, LongAdder> successesByScenario = new ConcurrentHashMap<>();
        private final List<ErrorSample> errorSamples = new ArrayList<>(10);

        void record(Outcome outcome, long latencyNanos, String scenarioName) {
            total.increment();
            increment(scenarioCounts, scenarioName);
            if (outcome.httpStatus() > 0) {
                increment(httpStatusCounts, outcome.httpStatus());
            }
            if (outcome.businessCode() != Integer.MIN_VALUE) {
                increment(businessCodeCounts, outcome.businessCode());
            }
            if (outcome.success()) {
                success.increment();
                increment(successesByScenario, scenarioName);
            } else {
                increment(failureCategories, outcome.category());
                addErrorSample(new ErrorSample(scenarioName, outcome.httpStatus(), outcome.businessCode(),
                        outcome.category(), outcome.message(), nanosToMillis(latencyNanos)));
            }
        }

        private static <K> void increment(Map<K, LongAdder> map, K key) {
            map.computeIfAbsent(key, ignored -> new LongAdder()).increment();
        }

        private synchronized void addErrorSample(ErrorSample sample) {
            if (errorSamples.size() < 10) {
                errorSamples.add(sample);
            }
        }

        Map<Integer, Long> httpStatusCountsSnapshot() {
            return sortedSnapshot(httpStatusCounts);
        }

        Map<Integer, Long> businessCodeCountsSnapshot() {
            return sortedSnapshot(businessCodeCounts);
        }

        Map<String, Long> failureCategoriesSnapshot() {
            return sortedDescSnapshot(failureCategories);
        }

        Map<String, Long> scenarioCountsSnapshot() {
            return sortedSnapshot(scenarioCounts);
        }

        Map<String, Long> successesByScenarioSnapshot() {
            return sortedSnapshot(successesByScenario);
        }

        List<ErrorSample> errorSamplesSnapshot() {
            synchronized (this) {
                return new ArrayList<>(errorSamples);
            }
        }

        private static <K> Map<K, Long> sortedSnapshot(Map<K, LongAdder> source) {
            List<Map.Entry<K, LongAdder>> entries = new ArrayList<>(source.entrySet());
            entries.sort((left, right) -> {
                int byValue = Long.compare(right.getValue().sum(), left.getValue().sum());
                if (byValue != 0) {
                    return byValue;
                }
                return String.valueOf(left.getKey()).compareTo(String.valueOf(right.getKey()));
            });
            Map<K, Long> result = new LinkedHashMap<>();
            for (Map.Entry<K, LongAdder> entry : entries) {
                result.put(entry.getKey(), entry.getValue().sum());
            }
            return result;
        }

        private static <K> Map<K, Long> sortedDescSnapshot(Map<K, LongAdder> source) {
            List<Map.Entry<K, LongAdder>> entries = new ArrayList<>(source.entrySet());
            entries.sort((left, right) -> Long.compare(right.getValue().sum(), left.getValue().sum()));
            Map<K, Long> result = new LinkedHashMap<>();
            for (Map.Entry<K, LongAdder> entry : entries) {
                result.put(entry.getKey(), entry.getValue().sum());
            }
            return result;
        }
    }

    private record Outcome(boolean success, int httpStatus, int businessCode, String category, String message) {
        static Outcome ok() {
            return new Outcome(true, 200, 0, "成功", "");
        }

        static Outcome failure(int httpStatus, int businessCode, String category, String message) {
            return new Outcome(false, httpStatus, businessCode, category, message);
        }

        static Outcome transport(String category, String message) {
            return new Outcome(false, -1, Integer.MIN_VALUE, category, message);
        }
    }

    private record ErrorSample(String scenario, int httpStatus, int businessCode, String category,
                               String message, double latencyMillis) {
    }

    private record Config(String baseUrl, String scenario, String token, long programId, long categoryId,
                          List<Long> ticketUserIds, int concurrency, int durationSeconds, int rampSeconds,
                          int timeoutMillis, String outputJson, int readRatioPercent, long showTimeId,
                          List<Buyer> buyers, int settlementTimeoutMs) {

        Config withCategoryId(long newCategoryId) {
            return new Config(baseUrl, scenario, token, programId, newCategoryId, ticketUserIds,
                    concurrency, durationSeconds, rampSeconds, timeoutMillis, outputJson, readRatioPercent,
                    showTimeId, buyers, settlementTimeoutMs);
        }

        int buyerCount() {
            return buyers.isEmpty() ? (token == null ? 0 : 1) : concurrency;
        }

        String describe() {
            return "scenario=" + scenario
                    + ", baseUrl=" + baseUrl
                    + ", concurrency=" + concurrency
                    + ", duration=" + durationSeconds + "s"
                    + ", ramp=" + rampSeconds + "s"
                    + ", timeout=" + timeoutMillis + "ms"
                    + ", 购票账号数=" + buyerCount();
        }
    }

    private record Buyer(String token, long ticketUserId) {
    }

    private record Settlement(int sampled, int created, long failed, long timedOut,
                              double acceptedP95Millis, double p95Millis) {
    }

    private static final class SettlementTracker {

        private static final int MAX_SAMPLES = 250;
        private final Config config;
        private final HttpClient client;
        private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
        private final AtomicInteger sampled = new AtomicInteger();
        private final LongAdder failed = new LongAdder();
        private final LongAdder timedOut = new LongAdder();
        private final List<Long> accepted = java.util.Collections.synchronizedList(new ArrayList<>());
        private final List<Long> created = java.util.Collections.synchronizedList(new ArrayList<>());

        SettlementTracker(Config config, HttpClient client) {
            this.config = config;
            this.client = client;
        }

        void track(String body, Buyer buyer, long startedAt, long acceptedAt) {
            if (config.settlementTimeoutMs() == 0 || sampled.get() >= MAX_SAMPLES) {
                return;
            }
            Matcher number = ORDER_NUMBER.matcher(body);
            if (!number.find() || sampled.getAndIncrement() >= MAX_SAMPLES) {
                return;
            }
            accepted.add(acceptedAt);
            String orderNumber = number.group(1);
            if (recordIfSettled(body, startedAt)) {
                return;
            }
            workers.submit(() -> poll(buyer, orderNumber, startedAt));
        }

        private void poll(Buyer buyer, String orderNumber, long startedAt) {
            HttpRequest status = HttpRequest.newBuilder(
                            URI.create(config.baseUrl() + "/api/order/orders/" + orderNumber + "/status")).
                    header("Authorization", "Bearer " + buyer.token()).
                    timeout(Duration.ofMillis(config.timeoutMillis())).
                    GET().build();
            long deadline = System.nanoTime() + Duration.ofMillis(config.settlementTimeoutMs()).toNanos();
            while (System.nanoTime() < deadline) {
                try {
                    Thread.sleep(500);
                    HttpResponse<String> response = client.send(status, HttpResponse.BodyHandlers.ofString());
                    if (response.statusCode() == 200 && extractCode(response.body()) == 0
                            && recordIfSettled(response.body(), startedAt)) {
                        return;
                    }
                } catch (IOException ignored) {
                    // 状态查询超时允许下一次轮询。
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            timedOut.increment();
        }

        private boolean recordIfSettled(String body, long startedAt) {
            if (PENDING.matcher(body).find()) {
                return false;
            }
            if (ORDER_FAILURE.matcher(body).find()) {
                failed.increment();
            } else {
                created.add(System.nanoTime() - startedAt);
            }
            return true;
        }

        Settlement finish() {
            workers.close();
            long[] ordered = created.stream().mapToLong(Long::longValue).sorted().toArray();
            long[] acceptedTimes = accepted.stream().mapToLong(Long::longValue).sorted().toArray();
            return new Settlement(acceptedTimes.length, ordered.length, failed.sum(), timedOut.sum(),
                    nanosToMillis(percentile(acceptedTimes, 95)), nanosToMillis(percentile(ordered, 95)));
        }
    }

    private record Report(Config config, LocalDateTime generatedAt, long startedAtEpochMillis,
                          long total, long success, long failure,
                          long elapsedMillis, double successRate, double qps, double successQps,
                          double avgMillis, double p50Millis, double p95Millis, double p99Millis, double maxMillis,
                          Map<Integer, Long> httpStatusCounts, Map<Integer, Long> businessCodeCounts,
                          Map<String, Long> failureCategories, Map<String, Long> scenarioCounts,
                          Map<String, Long> successesByScenario,
                          List<ErrorSample> errorSamples, Settlement settlement, boolean passed, double passThreshold) {
    }

    /**
     * 统一用 UTF-8 写控制台：Windows 默认控制台编码是 GBK，java 的 System.out 会按本地编码输出，
     * 被 IDE/CI/终端以 UTF-8 解码时中文会乱码。显式改成 UTF-8 后，现代终端与自动化采集都能正确显示；
     * 若在旧版 GBK 控制台看到乱码，执行 `chcp 65001` 或改用 Windows Terminal 即可。
     */
    private static void forceUtf8Console() {
        try {
            System.setOut(new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8));
        } catch (RuntimeException ignored) {
            // 重定向失败不阻断压测，退化为默认编码即可
        }
    }

    private static void printUsage() {
        System.out.println("""
                Ticket-System 零依赖压测器（JDK 21+，单文件，可直接运行）

                用法:
                  java tools/loadtest/LoadTest.java [参数...]

                必填/常用参数:
                  --base-url <url>          目标网关，默认 http://localhost:8080
                  --scenario <name>         read-programs | order-create | mixed，默认 read-programs
                  --token <jwt>             登录 JWT；读接口可空，order-create/mixed 必填
                  --users-file <path>       多用户文件，每行 JWT,购票人ID；并发数不能超过独立账号数
                  --show-time-id <id>      购票场次 ID；多场次活动应指定
                  --settlement-timeout-ms <ms>  按状态接口采样首 250 个受理订单，0 关闭（默认）
                  --program-id <id>         节目ID，默认 1001
                  --category-id <id>        票档ID；默认 0 = 启动时自动从 /categories 解析
                  --ticket-user-ids <ids>   购票人ID，逗号分隔；quantity 固定 1，只用第一个
                  --concurrency <n>         并发数，默认 20，范围 1~2000
                  --duration-seconds <n>    总时长（含爬坡），默认 30
                  --ramp-seconds <n>        爬坡秒数，默认 0，必须小于总时长
                  --timeout-ms <n>          单请求超时，默认 3000
                  --output-json <path>      可选：把机器可读结果写到该文件
                  --read-ratio <0~100>      mixed 场景读请求占比，默认 80
                  --help                    显示本帮助

                场景说明:
                  read-programs  GET /api/program/programs?page=1..5&size=10[&keyword=...]
                                 判定成功 = HTTP 200 且响应 code==0
                  order-create   POST /api/order/orders
                                 body: {programId,categoryId,quantity:1,ticketUserIds:[...],
                                        clientToken:"lt-<uuid>",seatMode:"NONE"}
                                 每次请求生成新 clientToken；成功/业务失败/HTTP 失败分开统计
                  mixed          按 --read-ratio 混合上述两种请求（默认 80% 读 / 20% 下单）

                统计口径:
                  成功率 = (HTTP 200 且 code==0) / 总请求；判定阈值 99%
                  延迟分位数 p50/p95/p99/max 基于客户端从发请求到读完响应体的耗时
                  失败同时按 HTTP 状态码与业务 code 分类；错误样例最多保留 10 条

                示例:
                  # 只读压测
                  java tools/loadtest/LoadTest.java --scenario read-programs --concurrency 50 --duration-seconds 60

                  # 下单压测（需 JWT + 购票人ID + 足够库存）
                  java tools/loadtest/LoadTest.java --scenario order-create --token %LT_JWT% \\
                      --program-id 1001 --category-id 2001 --ticket-user-ids 12 \\
                      --concurrency 20 --duration-seconds 60 --output-json tools/loadtest/order.json

                  # 混合压测
                  java tools/loadtest/LoadTest.java --scenario mixed --token %LT_JWT% \\
                      --ticket-user-ids 12 --concurrency 40 --duration-seconds 120

                注意:
                  - order-create 会真实扣库存并生成订单；单次 1 张，库存不足会按 40903 计入失败。
                  - 网关默认对 /api/order/** 限流 60 次/分钟/用户，高并发下单前请先调大或关闭限流，
                    否则大量 429 属于预期受控失败（见 docs/performance.md）。
                """);
    }
}
