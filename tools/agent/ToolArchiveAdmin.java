import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

/**
 * 工具结果归档管理员解密命令行。
 * <p>
 * 按 handle 查询 ticket_agent.d_agent_tool_archive（deleted=0），用 AES-256-GCM 解密
 * encrypted_raw_payload 并把未脱敏原文原样写到标准输出。仅供管理员在运维终端使用，
 * 不提供 HTTP 接口；模型和前端只能看到脱敏后的归档内容。
 * </p>
 */
public class ToolArchiveAdmin {

    private static final int EXIT_OK = 0;

    private static final int EXIT_USAGE = 2;

    private static final int EXIT_CONFIG = 3;

    private static final int EXIT_NOT_FOUND = 4;

    private static final int EXIT_NO_PAYLOAD = 5;

    private static final int EXIT_DECRYPT_FAILED = 6;

    private static final int EXIT_DATABASE_FAILED = 7;

    private static final String JDBC_DRIVER = "com.mysql.cj.jdbc.Driver";

    private static final String JDBC_URL_TEMPLATE = "jdbc:mysql://%s:%d/ticket_agent"
            + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
            + "&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=30000";

    private static final String ARCHIVE_QUERY = "SELECT COALESCE(encrypted_raw_payload, '')"
            + " FROM ticket_agent.d_agent_tool_archive"
            + " WHERE handle = ? AND deleted = 0";

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    private static final String KEY_ENVIRONMENT_VARIABLE = "AGENT_TOOL_ARCHIVE_KEY";

    private static final int KEY_LENGTH = 32;

    private static final int IV_LENGTH = 12;

    private static final int TAG_LENGTH = 16;

    private static final int TAG_BITS = TAG_LENGTH * 8;

    private static final int HANDLE_MAX_LENGTH = 64;

    private ToolArchiveAdmin() {
    }

    /**
     * 入口：解析 handle、读取环境变量、查询归档并输出明文。
     *
     * @param args 仅支持一个 handle，或 --help / -h
     */
    public static void main(String[] args) {
        // 固定使用 UTF-8 输出，避免 Windows 控制台默认代码页损坏明文中的中文或特殊字符。
        PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8);
        int exitCode = execute(args, out, err);
        if (exitCode != EXIT_OK) {
            System.exit(exitCode);
        }
    }

    private static int execute(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 1 && ("--help".equals(args[0]) || "-h".equals(args[0]))) {
            printUsage(out);
            return EXIT_OK;
        }
        if (args.length != 1 || args[0].startsWith("-")) {
            String message = args.length == 1 && args[0].startsWith("-")
                    ? "未知参数：" + args[0]
                    : "参数错误：需要且仅需要一个 handle";
            err.println(message);
            printUsage(err);
            return EXIT_USAGE;
        }
        String handle = args[0].trim();
        if (handle.isEmpty() || handle.length() > HANDLE_MAX_LENGTH) {
            err.println("handle 不合法：不能为空，且长度不能超过 " + HANDLE_MAX_LENGTH + " 个字符");
            return EXIT_USAGE;
        }

        String keyBase64 = readEnvironment(KEY_ENVIRONMENT_VARIABLE);
        String host = readEnvironment("MYSQL_HOST").trim();
        String portText = readEnvironment("MYSQL_PORT").trim();
        String user = readEnvironment("MYSQL_USER").trim();
        String password = readEnvironment("MYSQL_PASSWORD");
        List<String> missing = new ArrayList<>();
        if (keyBase64.isBlank()) {
            missing.add(KEY_ENVIRONMENT_VARIABLE);
        }
        if (host.isEmpty()) {
            missing.add("MYSQL_HOST");
        }
        if (portText.isEmpty()) {
            missing.add("MYSQL_PORT");
        }
        if (user.isEmpty()) {
            missing.add("MYSQL_USER");
        }
        if (password.isBlank()) {
            missing.add("MYSQL_PASSWORD");
        }
        if (!missing.isEmpty()) {
            err.println("缺少环境变量：" + String.join("、", missing));
            err.println("提示：请按 docs/deployment.md 设置上述环境变量（Docker Compose 宿主机连 MySQL 默认"
                    + " 127.0.0.1:13306，账号密码取自 docker\\.env）；密钥和密码只放环境变量，不要写入命令行或文件");
            return EXIT_CONFIG;
        }

        SecretKeySpec key;
        int port;
        try {
            key = parseKey(keyBase64);
            port = parsePort(portText);
        } catch (IllegalArgumentException e) {
            err.println("配置无效：" + e.getMessage());
            return EXIT_CONFIG;
        }

        try {
            Class.forName(JDBC_DRIVER);
        } catch (ClassNotFoundException e) {
            err.println("未找到 MySQL JDBC 驱动（" + JDBC_DRIVER
                    + "）。请通过 tools/agent/decrypt-tool-archive.ps1 运行，"
                    + "或用 --class-path 加入 mysql-connector-j 驱动 jar");
            return EXIT_CONFIG;
        }

        Optional<String> encryptedPayload;
        try {
            encryptedPayload = findEncryptedPayload(handle, host, port, user, password);
        } catch (SQLException e) {
            err.println("数据库访问失败：" + e.getMessage());
            return EXIT_DATABASE_FAILED;
        }
        if (encryptedPayload.isEmpty()) {
            err.println("未找到 handle=" + handle + " 的归档记录（deleted=0 中不存在）");
            return EXIT_NOT_FOUND;
        }
        String encodedPayload = encryptedPayload.get();
        if (encodedPayload.isBlank()) {
            err.println("归档记录 handle=" + handle
                    + " 没有加密原文（encrypted_raw_payload 为空），无法解密");
            return EXIT_NO_PAYLOAD;
        }

        String plaintext;
        try {
            plaintext = decrypt(encodedPayload, key);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            err.println("解密失败：" + e.getMessage()
                    + "。请确认 " + KEY_ENVIRONMENT_VARIABLE + " 与归档时使用的密钥一致，且密文未被篡改");
            return EXIT_DECRYPT_FAILED;
        }
        // 原样输出，不追加换行，便于脚本继续处理明文。
        out.print(plaintext);
        out.flush();
        return EXIT_OK;
    }

    /**
     * 密文格式与 ToolArchiveCipher 一致：Base64(12 字节 IV + ciphertext + 16 字节 GCM tag)。
     */
    private static String decrypt(String encodedPayload, SecretKeySpec key) throws GeneralSecurityException {
        byte[] payload = Base64.getDecoder().decode(encodedPayload.trim());
        if (payload.length < IV_LENGTH + TAG_LENGTH) {
            throw new IllegalArgumentException("密文长度不足");
        }
        byte[] iv = Arrays.copyOfRange(payload, 0, IV_LENGTH);
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
        byte[] plaintext = cipher.doFinal(payload, IV_LENGTH, payload.length - IV_LENGTH);
        return new String(plaintext, StandardCharsets.UTF_8);
    }

    private static Optional<String> findEncryptedPayload(String handle, String host, int port,
                                                          String user, String password) throws SQLException {
        String url = String.format(JDBC_URL_TEMPLATE, host, port);
        try (Connection connection = DriverManager.getConnection(url, user, password);
             PreparedStatement statement = connection.prepareStatement(ARCHIVE_QUERY)) {
            statement.setString(1, handle);
            try (ResultSet results = statement.executeQuery()) {
                if (!results.next()) {
                    return Optional.empty();
                }
                return Optional.of(results.getString(1));
            }
        }
    }

    private static SecretKeySpec parseKey(String base64Key) {
        byte[] decodedKey;
        try {
            decodedKey = Base64.getDecoder().decode(base64Key.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(KEY_ENVIRONMENT_VARIABLE + " 不是合法的 Base64 字符串");
        }
        if (decodedKey.length != KEY_LENGTH) {
            throw new IllegalArgumentException(KEY_ENVIRONMENT_VARIABLE + " 解码后必须为 " + KEY_LENGTH
                    + " 字节，当前为 " + decodedKey.length + " 字节");
        }
        return new SecretKeySpec(decodedKey, "AES");
    }

    private static int parsePort(String portText) {
        int port;
        try {
            port = Integer.parseInt(portText);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("MYSQL_PORT 必须是 1-65535 的整数");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("MYSQL_PORT 必须是 1-65535 的整数");
        }
        return port;
    }

    private static String readEnvironment(String name) {
        String value = System.getenv(name);
        return value == null ? "" : value;
    }

    private static void printUsage(PrintStream out) {
        out.println("用法：");
        out.println("  .\\tools\\agent\\decrypt-tool-archive.ps1 <handle>");
        out.println("  java --class-path <mysql-connector-j.jar> tools/agent/ToolArchiveAdmin.java <handle>");
        out.println();
        out.println("说明：");
        out.println("  按 handle 查询 ticket_agent.d_agent_tool_archive（deleted=0），解密 encrypted_raw_payload，");
        out.println("  并把未脱敏原文原样写到标准输出（不追加换行）。仅供管理员运维使用，模型和前端不可见原文。");
        out.println();
        out.println("环境变量（均必填）：");
        out.println("  " + KEY_ENVIRONMENT_VARIABLE + "  Base64 编码的 32 字节 AES-256-GCM 密钥，与 agent-service 一致");
        out.println("  MYSQL_HOST / MYSQL_PORT / MYSQL_USER / MYSQL_PASSWORD  ticket_agent 库连接信息");
        out.println();
        out.println("选项：--help, -h  显示本帮助");
        out.println("退出码：0 成功；2 用法错误；3 配置缺失/非法；4 查无记录；5 记录无加密原文；6 解密失败；7 数据库访问失败");
    }
}
