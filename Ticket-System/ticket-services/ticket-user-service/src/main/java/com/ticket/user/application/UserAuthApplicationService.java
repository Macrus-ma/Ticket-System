package com.ticket.user.application;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.constant.CommonConstants;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.common.security.jwt.JwtProperties;
import com.ticket.common.security.jwt.JwtTokenProvider;
import com.ticket.user.application.command.LoginCommand;
import com.ticket.user.application.command.RegisterCommand;
import com.ticket.user.domain.model.User;
import com.ticket.user.domain.repository.CaptchaRepository;
import com.ticket.user.domain.repository.ChannelCacheReader;
import com.ticket.user.domain.repository.LoginSessionRepository;
import com.ticket.user.domain.repository.UserRepository;
import com.ticket.user.domain.service.CaptchaGenerator;
import com.ticket.user.domain.service.PasswordPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 注册 / 登录 / 登出用例编排。
 * <p>
 * 事务边界只放在应用层；Redis 操作不参与数据库事务，失败顺序上先校验验证码、后写库，
 * 避免验证码被消费但用户没落库的“半成功”状态被利用。
 * </p>
 * <p>
 * 登录账号支持手机号与邮箱两种（d_user.mobile 与 d_user.email 各自唯一，邮箱注册的用户 mobile 为 NULL）。
 * 渠道登录是简化版：只校验渠道存在且启用，JWT 仍走项目统一契约，渠道编码只记入登录日志，
 * 这样不必修改公共 JWT 的 claim 结构，后续需要“渠道身份参与鉴权”时再扩展公共模块。
 * </p>
 */
@Service
public class UserAuthApplicationService {

    private static final Logger log = LoggerFactory.getLogger(UserAuthApplicationService.class);

    /** 连续失败达到该次数后锁定，窗口由 Redis 计数键 TTL 控制（15 分钟） */
    private static final int MAX_LOGIN_FAILURES = 5;
    private static final Duration CAPTCHA_TTL = Duration.ofSeconds(60);
    private static final int CAPTCHA_LENGTH = 4;

    /** 与 d_user.mobile 的既有规则保持一致 */
    private static final Pattern MOBILE_PATTERN = Pattern.compile("^1[3-9]\\d{9}$");

    /** 只做“像邮箱”的基础校验，不追求完整 RFC 5322；最终可达性由邮件投递环节确认 */
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");

    /** 与 d_user.email VARCHAR(100)、d_user.nick_name VARCHAR(50) 对齐 */
    private static final int MAX_EMAIL_LENGTH = 100;
    private static final int MAX_NICK_NAME_LENGTH = 50;

    private final UserRepository userRepository;
    private final CaptchaRepository captchaRepository;
    private final LoginSessionRepository loginSessionRepository;
    private final ChannelCacheReader channelCacheReader;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final JwtProperties jwtProperties;
    private final CaptchaGenerator captchaGenerator;

    public UserAuthApplicationService(UserRepository userRepository,
                                      CaptchaRepository captchaRepository,
                                      LoginSessionRepository loginSessionRepository,
                                      ChannelCacheReader channelCacheReader,
                                      PasswordEncoder passwordEncoder,
                                      JwtTokenProvider jwtTokenProvider,
                                      JwtProperties jwtProperties,
                                      CaptchaGenerator captchaGenerator) {
        this.userRepository = userRepository;
        this.captchaRepository = captchaRepository;
        this.loginSessionRepository = loginSessionRepository;
        this.channelCacheReader = channelCacheReader;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenProvider = jwtTokenProvider;
        this.jwtProperties = jwtProperties;
        this.captchaGenerator = captchaGenerator;
    }

    public CaptchaResult issueCaptcha() {
        String captchaId = SnowflakeIdGenerator.getInstance().nextIdString();
        String code = captchaGenerator.randomCode(CAPTCHA_LENGTH);
        captchaRepository.save(captchaId, code, CAPTCHA_TTL);
        return new CaptchaResult(captchaId, captchaGenerator.renderBase64(code));
    }

    @Transactional(rollbackFor = Exception.class)
    public User register(RegisterCommand command) {
        String mobile = trimToNull(command.mobile());
        String email = normalizeEmail(command.email());
        if (mobile == null && email == null) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "手机号与邮箱至少填写一个");
        }
        if (mobile != null && !MOBILE_PATTERN.matcher(mobile).matches()) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "手机号格式不正确");
        }
        if (email != null && (email.length() > MAX_EMAIL_LENGTH || !EMAIL_PATTERN.matcher(email).matches())) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "邮箱格式不正确");
        }
        if (!PasswordPolicy.isValid(command.password())) {
            throw new BusinessException(ResultCode.PARAM_INVALID, PasswordPolicy.invalidMessage());
        }
        if (mobile != null) {
            // 手机号注册完全沿用旧流程：先校验验证码再判断是否已注册，避免攻击者无成本枚举手机号
            if (!captchaRepository.verifyAndRemove(command.captchaId(), command.captchaCode())) {
                throw new BusinessException(ResultCode.CAPTCHA_ERROR, "验证码错误或已过期，请重新获取");
            }
            if (userRepository.existsByMobile(mobile)) {
                throw new BusinessException(ResultCode.CONFLICT, "该手机号已注册，请直接登录");
            }
        } else {
            // 邮箱注册不强制图形验证码：目前没有短信/邮件发送通道，图形验证码无法与邮箱绑定，
            // 强制要求只会把真正的邮箱用户挡在门外。上线前应接入“邮箱验证码”并在此处校验；
            // 现阶段先保留邮箱唯一性校验，账号枚举风险与手机号注册冲突提示同级。
            if (userRepository.existsByEmail(email)) {
                throw new BusinessException(ResultCode.CONFLICT, "该邮箱已注册，请直接登录");
            }
        }

        String nickName = resolveNickName(command.nickName(), mobile, email);
        User user = new User(
                SnowflakeIdGenerator.getInstance().nextId(),
                mobile,
                passwordEncoder.encode(command.password()),
                nickName,
                "",
                email,
                CommonConstants.ROLE_USER,
                1);
        userRepository.save(user);
        log.info("用户注册成功 userId={} mobile={} email={}", user.id(), mobile, email);
        return user;
    }

    public LoginResult login(LoginCommand command) {
        String account = resolveAccount(command);
        String channelCode = normalizeChannelCode(command.channelCode());
        // 带渠道编码时先校验渠道可用：渠道不存在/禁用直接 403，不进入账号密码校验，避免白跑一次 Redis 锁定计数
        checkChannelAvailable(channelCode);

        if (loginSessionRepository.getFailureCount(account) >= MAX_LOGIN_FAILURES) {
            throw new BusinessException(ResultCode.LOGIN_LOCKED, "登录失败次数过多，请 15 分钟后再试");
        }

        User user = (isEmail(account)
                ? userRepository.findByEmail(account)
                : userRepository.findByMobile(account)).orElse(null);
        if (user == null) {
            // 账号不存在与密码错误返回同一提示，避免用户枚举（手机号/邮箱两种账号一致）
            loginSessionRepository.incrementFailure(account);
            throw new BusinessException(ResultCode.PASSWORD_ERROR, "账号或密码错误");
        }
        if (!user.isEnabled()) {
            throw new BusinessException(ResultCode.ACCOUNT_DISABLED, "账号已被禁用，请联系管理员");
        }
        if (!passwordEncoder.matches(command.password(), user.password())) {
            int failures = loginSessionRepository.incrementFailure(account);
            if (failures >= MAX_LOGIN_FAILURES) {
                log.warn("登录失败次数达到上限，账号锁定 15 分钟 account={}", account);
                throw new BusinessException(ResultCode.LOGIN_LOCKED, "登录失败次数过多，账号已锁定 15 分钟");
            }
            throw new BusinessException(ResultCode.PASSWORD_ERROR,
                    "账号或密码错误，还可尝试 " + (MAX_LOGIN_FAILURES - failures) + " 次");
        }

        loginSessionRepository.clearFailure(account);
        String token = jwtTokenProvider.createToken(user.id(), user.role());
        // 会话 TTL 与 JWT 保持一致，网关可据此实现强制下线；这里不存密码等敏感信息
        loginSessionRepository.saveSession(user.id(), token, Duration.ofMinutes(jwtProperties.getExpireMinutes()));
        log.info("用户登录成功 userId={} account={} channelCode={}", user.id(), account,
                channelCode == null ? "-" : channelCode);
        return new LoginResult(token, user);
    }

    public void logout() {
        Long userId = UserContext.requireUserId();
        loginSessionRepository.deleteSession(userId);
        log.info("用户登出 userId={}", userId);
    }

    /**
     * 归一化登录账号：优先用新字段 account，为空时回退旧字段 mobile。
     * 含 @ 视为邮箱（统一小写，避免大小写导致查不到），否则按手机号校验。
     */
    private String resolveAccount(LoginCommand command) {
        if (command == null) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "登录参数不能为空");
        }
        String account = command.account() == null ? null : command.account().trim();
        if (!StringUtils.hasText(account)) {
            account = command.mobile() == null ? null : command.mobile().trim();
        }
        if (!StringUtils.hasText(account)) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "请输入手机号或邮箱");
        }
        if (isEmail(account)) {
            if (account.length() > MAX_EMAIL_LENGTH || !EMAIL_PATTERN.matcher(account).matches()) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "邮箱格式不正确");
            }
            return account.toLowerCase(Locale.ROOT);
        }
        if (!MOBILE_PATTERN.matcher(account).matches()) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "手机号格式不正确");
        }
        return account;
    }

    private boolean isEmail(String account) {
        return account.indexOf('@') >= 0;
    }

    /** 渠道编码为空表示普通登录；非空表示渠道登录，需要校验渠道配置 */
    private String normalizeChannelCode(String channelCode) {
        return StringUtils.hasText(channelCode) ? channelCode.trim() : null;
    }

    private void checkChannelAvailable(String channelCode) {
        if (channelCode == null) {
            return;
        }
        channelCacheReader.findEnabled(channelCode)
                .orElseThrow(() -> new BusinessException(ResultCode.FORBIDDEN, "渠道不可用"));
    }

    private String normalizeEmail(String email) {
        String normalized = trimToNull(email);
        return normalized == null ? null : normalized.toLowerCase(Locale.ROOT);
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** 昵称缺省：手机号取后四位；邮箱取 @ 前缀（过长截断），保证不超过 d_user.nick_name VARCHAR(50) */
    private String resolveNickName(String nickName, String mobile, String email) {
        if (StringUtils.hasText(nickName)) {
            return nickName.trim();
        }
        String suffix = mobile != null ? mobile.substring(mobile.length() - 4) : localPart(email);
        String defaultNickName = "用户" + suffix;
        return defaultNickName.length() > MAX_NICK_NAME_LENGTH
                ? defaultNickName.substring(0, MAX_NICK_NAME_LENGTH)
                : defaultNickName;
    }

    private String localPart(String email) {
        int atIndex = email.indexOf('@');
        String local = atIndex > 0 ? email.substring(0, atIndex) : email;
        return local.length() > 20 ? local.substring(0, 20) : local;
    }
}
