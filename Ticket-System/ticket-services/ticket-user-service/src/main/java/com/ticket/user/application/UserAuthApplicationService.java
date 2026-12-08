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
import com.ticket.user.domain.repository.LoginSessionRepository;
import com.ticket.user.domain.repository.UserRepository;
import com.ticket.user.domain.service.CaptchaGenerator;
import com.ticket.user.domain.service.PasswordPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;

/**
 * 注册 / 登录 / 登出用例编排。
 * <p>
 * 事务边界只放在应用层；Redis 操作不参与数据库事务，失败顺序上先校验验证码、后写库，
 * 避免验证码被消费但用户没落库的“半成功”状态被利用。
 */
@Service
public class UserAuthApplicationService {

    private static final Logger log = LoggerFactory.getLogger(UserAuthApplicationService.class);

    /** 连续失败达到该次数后锁定，窗口由 Redis 计数键 TTL 控制（15 分钟） */
    private static final int MAX_LOGIN_FAILURES = 5;
    private static final Duration CAPTCHA_TTL = Duration.ofSeconds(60);
    private static final int CAPTCHA_LENGTH = 4;

    private final UserRepository userRepository;
    private final CaptchaRepository captchaRepository;
    private final LoginSessionRepository loginSessionRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final JwtProperties jwtProperties;
    private final CaptchaGenerator captchaGenerator;

    public UserAuthApplicationService(UserRepository userRepository,
                                      CaptchaRepository captchaRepository,
                                      LoginSessionRepository loginSessionRepository,
                                      PasswordEncoder passwordEncoder,
                                      JwtTokenProvider jwtTokenProvider,
                                      JwtProperties jwtProperties,
                                      CaptchaGenerator captchaGenerator) {
        this.userRepository = userRepository;
        this.captchaRepository = captchaRepository;
        this.loginSessionRepository = loginSessionRepository;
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
        if (!PasswordPolicy.isValid(command.password())) {
            throw new BusinessException(ResultCode.PARAM_INVALID, PasswordPolicy.invalidMessage());
        }
        // 先校验验证码再判断手机号是否存在，避免攻击者无成本枚举已注册手机号
        if (!captchaRepository.verifyAndRemove(command.captchaId(), command.captchaCode())) {
            throw new BusinessException(ResultCode.CAPTCHA_ERROR, "验证码错误或已过期，请重新获取");
        }
        String mobile = command.mobile().trim();
        if (userRepository.existsByMobile(mobile)) {
            throw new BusinessException(ResultCode.CONFLICT, "该手机号已注册，请直接登录");
        }

        String nickName = command.nickName() == null || command.nickName().isBlank()
                ? "用户" + mobile.substring(mobile.length() - 4)
                : command.nickName().trim();
        User user = new User(
                SnowflakeIdGenerator.getInstance().nextId(),
                mobile,
                passwordEncoder.encode(command.password()),
                nickName,
                "",
                null,
                CommonConstants.ROLE_USER,
                1);
        userRepository.save(user);
        log.info("用户注册成功 userId={} mobile={}", user.id(), mobile);
        return user;
    }

    public LoginResult login(LoginCommand command) {
        String mobile = command.mobile().trim();
        if (loginSessionRepository.getFailureCount(mobile) >= MAX_LOGIN_FAILURES) {
            throw new BusinessException(ResultCode.LOGIN_LOCKED, "登录失败次数过多，请 15 分钟后再试");
        }

        User user = userRepository.findByMobile(mobile).orElse(null);
        if (user == null) {
            // 手机号不存在与密码错误返回同一提示，避免用户枚举
            loginSessionRepository.incrementFailure(mobile);
            throw new BusinessException(ResultCode.PASSWORD_ERROR, "账号或密码错误");
        }
        if (!user.isEnabled()) {
            throw new BusinessException(ResultCode.ACCOUNT_DISABLED, "账号已被禁用，请联系管理员");
        }
        if (!passwordEncoder.matches(command.password(), user.password())) {
            int failures = loginSessionRepository.incrementFailure(mobile);
            if (failures >= MAX_LOGIN_FAILURES) {
                log.warn("登录失败次数达到上限，账号锁定 15 分钟 mobile={}", mobile);
                throw new BusinessException(ResultCode.LOGIN_LOCKED, "登录失败次数过多，账号已锁定 15 分钟");
            }
            throw new BusinessException(ResultCode.PASSWORD_ERROR,
                    "账号或密码错误，还可尝试 " + (MAX_LOGIN_FAILURES - failures) + " 次");
        }

        loginSessionRepository.clearFailure(mobile);
        String token = jwtTokenProvider.createToken(user.id(), user.role());
        // 会话 TTL 与 JWT 保持一致，网关可据此实现强制下线；这里不存密码等敏感信息
        loginSessionRepository.saveSession(user.id(), token, Duration.ofMinutes(jwtProperties.getExpireMinutes()));
        log.info("用户登录成功 userId={} mobile={}", user.id(), mobile);
        return new LoginResult(token, user);
    }

    public void logout() {
        Long userId = UserContext.requireUserId();
        loginSessionRepository.deleteSession(userId);
        log.info("用户登出 userId={}", userId);
    }
}
