package com.ticket.user.application;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.constant.CommonConstants;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.exception.ForbiddenException;
import com.ticket.common.core.exception.NotFoundException;
import com.ticket.common.core.exception.UnauthorizedException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.common.security.jwt.JwtProperties;
import com.ticket.common.security.jwt.JwtTokenProvider;
import com.ticket.user.application.CaptchaResult;
import com.ticket.user.application.LoginResult;
import com.ticket.user.application.command.LoginCommand;
import com.ticket.user.application.command.RegisterCommand;
import com.ticket.user.domain.model.User;
import com.ticket.user.domain.repository.CaptchaRepository;
import com.ticket.user.domain.repository.ChannelCacheReader;
import com.ticket.user.domain.repository.LoginSessionRepository;
import com.ticket.user.domain.repository.UserRepository;
import com.ticket.user.domain.service.CaptchaGenerator;
import com.ticket.user.domain.service.PasswordPolicy;
import com.ticket.user.application.UserAuthService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/** 注册、登录与账号凭证变更。登录和凭证变更共用用户行锁，避免并发签发出已被撤销的会话。 */
@Service
public class UserAuthServiceImpl implements UserAuthService {

    private static final Logger log = LoggerFactory.getLogger(UserAuthServiceImpl.class);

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

    public UserAuthServiceImpl(UserRepository userRepository,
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

    @Override
    public CaptchaResult issueCaptcha() {
        String captchaId = SnowflakeIdGenerator.getInstance().nextIdString();
        String code = captchaGenerator.randomCode(CAPTCHA_LENGTH);
        captchaRepository.save(captchaId, code, CAPTCHA_TTL);
        return new CaptchaResult(captchaId, captchaGenerator.renderBase64(code));
    }

    @Override
    public boolean verifyCaptcha(String captchaId, String captchaCode) {
        if (captchaId == null || captchaId.isBlank() || captchaCode == null || captchaCode.isBlank()) {
            return false;
        }
        return captchaRepository.verifyAndRemove(captchaId, captchaCode);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public User register(RegisterCommand command) {
        String mobile = command.mobile();
        String email = command.email();
        // 跨字段约束：手机号与邮箱至少填一个（单字段注解无法表达，只能在这里校验）
        if (mobile == null && email == null) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "手机号与邮箱至少填写一个");
        }
        // 密码强度是业务规则：Bean Validation 只保证非空与 8-32 位，是否混合字母数字由领域策略统一校验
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
        } else if (userRepository.existsByEmail(email)) {
            // 邮箱注册不强制图形验证码：目前没有短信/邮件发送通道，图形验证码无法与邮箱绑定，
            // 强制要求只会把真正的邮箱用户挡在门外。上线前应接入“邮箱验证码”并在此处校验；
            // 现阶段先保留邮箱唯一性校验，账号枚举风险与手机号注册冲突提示同级。
            throw new BusinessException(ResultCode.CONFLICT, "该邮箱已注册，请直接登录");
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
                1,
                LocalDateTime.now());
        userRepository.save(user);
        log.info("用户注册成功 userId={}", user.id());
        return user;
    }

    @Override
    @Transactional
    public LoginResult login(LoginCommand command) {
        String account = resolveAccount(command);
        String channelCode = command.channelCode();
        // 带渠道编码时先校验渠道可用：渠道不存在/禁用直接 403，不进入账号密码校验，避免白跑一次 Redis 锁定计数
        checkChannelAvailable(channelCode);

        if (loginSessionRepository.getFailureCount(account) >= MAX_LOGIN_FAILURES) {
            throw new BusinessException(ResultCode.LOGIN_LOCKED, "登录失败次数过多，请 15 分钟后再试");
        }

        // 账号不存在与密码错误走同一分支（userNotFound 计数并抛同一提示），避免用户枚举
        User candidate = findUserByAccount(account).orElseGet(() -> userNotFound(account));
        User user = userRepository.lockById(candidate.id()).orElseGet(() -> userNotFound(account));
        if (!user.isEnabled()) {
            throw new BusinessException(ResultCode.ACCOUNT_DISABLED, "账号已被禁用，请联系管理员");
        }
        if (!passwordEncoder.matches(command.password(), user.password())) {
            int failures = loginSessionRepository.incrementFailure(account);
            if (failures >= MAX_LOGIN_FAILURES) {
                log.warn("登录失败次数达到上限，账号锁定 15 分钟 account={}", maskedAccount(account));
                throw new BusinessException(ResultCode.LOGIN_LOCKED, "登录失败次数过多，账号已锁定 15 分钟");
            }
            throw new BusinessException(ResultCode.PASSWORD_ERROR,
                    "账号或密码错误，还可尝试 " + (MAX_LOGIN_FAILURES - failures) + " 次");
        }

        loginSessionRepository.clearFailure(account);
        String sessionId = UUID.randomUUID().toString();
        String token = jwtTokenProvider.createToken(user.id(), user.role(), sessionId);
        loginSessionRepository.saveSession(user.id(), sessionId, Duration.ofMinutes(jwtProperties.getExpireMinutes()));
        log.info("用户登录成功 userId={} channelCode={}", user.id(), channelCode == null ? "-" : channelCode);
        return new LoginResult(token, user);
    }

    @Override
    public void logout() {
        Long userId = UserContext.requireUserId();
        String sessionId = UserContext.get().sessionId();
        if (sessionId == null) {
            throw new UnauthorizedException(ResultCode.UNAUTHORIZED.getMessage());
        }
        loginSessionRepository.deleteSession(userId, sessionId);
        log.info("用户登出 userId={}", userId);
    }

    @Override
    @Transactional
    public void changePassword(String oldPassword, String newPassword) {
        User user = lockUser(UserContext.requireUserId());
        if (!user.isEnabled()) {
            throw new BusinessException(ResultCode.ACCOUNT_DISABLED, "账号已被禁用，请联系管理员");
        }
        if (!passwordEncoder.matches(oldPassword, user.password())) {
            throw new BusinessException(ResultCode.PASSWORD_ERROR, "原密码错误");
        }
        if (!PasswordPolicy.isValid(newPassword)) {
            throw new BusinessException(ResultCode.PARAM_INVALID, PasswordPolicy.invalidMessage());
        }
        userRepository.updatePassword(user.id(), passwordEncoder.encode(newPassword));
        loginSessionRepository.revokeAll(user.id());
        log.info("用户密码已修改 userId={}", user.id());
    }

    @Override
    @Transactional
    public void changeStatus(Long userId, boolean enabled) {
        if (!UserContext.isAdmin()) {
            throw new ForbiddenException();
        }
        User user = lockUser(userId);
        if (!CommonConstants.ROLE_USER.equals(user.role())) {
            throw new ForbiddenException("仅支持管理普通用户");
        }
        userRepository.updateStatus(userId, enabled ? 1 : 0);
        if (!enabled) {
            loginSessionRepository.revokeAll(userId);
        }
        log.info("用户状态已更新 userId={} enabled={} operator={}", userId, enabled, UserContext.getUserId());
    }

    private User lockUser(Long userId) {
        return userRepository.lockById(userId).orElseThrow(() -> new NotFoundException(ResultCode.USER_NOT_FOUND));
    }

    private String maskedAccount(String account) {
        if (isEmail(account)) {
            return "***@" + account.substring(account.indexOf('@') + 1);
        }
        return account.substring(0, 3) + "****" + account.substring(account.length() - 4);
    }

    /**
     * 归一化登录账号：优先用新字段 account，为空时回退旧字段 mobile（二者已由请求 DTO trim 并空白转 null）。
     * account 是手机号/邮箱联合类型，DTO 无法挂格式注解，因此格式与大小写归一化仍在本方法完成：
     * 含 @ 视为邮箱（统一小写，避免大小写导致查不到），否则按手机号校验。
     */
    private String resolveAccount(LoginCommand command) {
        String account = firstNonBlank(command.account(), command.mobile());
        return isEmail(account) ? validateAccountEmail(account) : validateAccountMobile(account);
    }

    /** account 与兼容旧字段 mobile 二选一，都未填写时给出统一提示 */
    private String firstNonBlank(String primary, String fallback) {
        if (StringUtils.hasText(primary)) {
            return primary;
        }
        if (StringUtils.hasText(fallback)) {
            return fallback;
        }
        throw new BusinessException(ResultCode.PARAM_INVALID, "请输入手机号或邮箱");
    }

    /** 邮箱账号：统一小写（避免大小写导致查不到），并做基础格式校验 */
    private String validateAccountEmail(String account) {
        if (account.length() > MAX_EMAIL_LENGTH || !EMAIL_PATTERN.matcher(account).matches()) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "邮箱格式不正确");
        }
        return account.toLowerCase(Locale.ROOT);
    }

    /** 手机号账号：account 字段是联合类型没有 DTO 正则，只能在这里校验格式 */
    private String validateAccountMobile(String account) {
        if (!MOBILE_PATTERN.matcher(account).matches()) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "手机号格式不正确");
        }
        return account;
    }

    private boolean isEmail(String account) {
        return account.indexOf('@') >= 0;
    }

    /** 渠道编码为空表示普通登录；非空表示渠道登录，需要校验渠道配置 */
    private void checkChannelAvailable(String channelCode) {
        if (channelCode == null) {
            return;
        }
        channelCacheReader.findEnabled(channelCode).
                orElseThrow(() -> new BusinessException(ResultCode.FORBIDDEN, "渠道不可用"));
    }

    /** 按账号类型查询用户：手机号与邮箱各自唯一，两种查询都要保留 */
    private Optional<User> findUserByAccount(String account) {
        return isEmail(account) ? userRepository.findByEmail(account) : userRepository.findByMobile(account);
    }

    /** 账号不存在：计入失败次数后抛与密码错误相同的提示，避免用户枚举（手机号/邮箱两种账号一致） */
    private User userNotFound(String account) {
        loginSessionRepository.incrementFailure(account);
        throw new BusinessException(ResultCode.PASSWORD_ERROR, "账号或密码错误");
    }

    /** 昵称缺省：手机号取后四位；邮箱取 @ 前缀（过长截断），保证不超过 d_user.nick_name VARCHAR(50) */
    private String resolveNickName(String nickName, String mobile, String email) {
        if (StringUtils.hasText(nickName)) {
            return nickName;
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
