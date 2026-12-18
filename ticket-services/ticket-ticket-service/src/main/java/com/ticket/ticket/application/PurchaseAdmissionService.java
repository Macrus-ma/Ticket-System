package com.ticket.ticket.application;

import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.api.ticket.dto.PurchaseAdmissionCommand;
import com.ticket.api.ticket.dto.PurchaseAdmissionResult;
import com.ticket.api.ticket.dto.PurchaseTicketUser;
import com.ticket.api.user.client.UserClient;
import com.ticket.api.user.dto.CaptchaVerifyCommand;
import com.ticket.api.user.dto.UserDTO;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.ticket.domain.model.PurchaseRule;
import com.ticket.ticket.domain.model.QuotaHolder;
import com.ticket.ticket.domain.model.RiskBlacklist;
import com.ticket.ticket.domain.model.RiskDecisionLog;
import com.ticket.ticket.domain.repository.PurchaseRuleRepository;
import com.ticket.ticket.domain.repository.QuotaRepository;
import com.ticket.ticket.domain.repository.RiskBlacklistRepository;
import com.ticket.ticket.domain.repository.RiskDecisionRepository;
import com.ticket.ticket.domain.repository.RiskRuleRepository;
import com.ticket.ticket.domain.service.IdNumberHasher;
import com.ticket.ticket.domain.service.RiskEvaluation;
import com.ticket.ticket.domain.service.RiskFactSource;
import com.ticket.ticket.domain.service.RiskFacts;
import com.ticket.ticket.domain.service.RiskRuleEngine;
import com.ticket.ticket.infrastructure.config.TicketProperties;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 下单准入用例：先风控评估与验证码挑战，再原子预占实名限购额度。
 * 按订单号幂等；验证码字段不落库，网络重试以订单号判断是否已占额度。
 */
@Service
public class PurchaseAdmissionService {

    private final QuotaRepository quotaRepository;
    private final PurchaseRuleRepository purchaseRuleRepository;
    private final RiskRuleRepository riskRuleRepository;
    private final RiskBlacklistRepository riskBlacklistRepository;
    private final RiskDecisionRepository riskDecisionRepository;
    private final RiskRuleEngine riskRuleEngine;
    private final RiskDecisionRecorder riskDecisionRecorder;
    private final QuotaReservationService quotaReservationService;
    private final UserAccountAgeCache accountAgeCache;
    private final UserClient userClient;
    private final ProgramClient programClient;
    private final IdNumberHasher idNumberHasher;
    private final TicketProperties properties;

    public PurchaseAdmissionService(QuotaRepository quotaRepository,
                                    PurchaseRuleRepository purchaseRuleRepository,
                                    RiskRuleRepository riskRuleRepository,
                                    RiskBlacklistRepository riskBlacklistRepository,
                                    RiskDecisionRepository riskDecisionRepository,
                                    RiskRuleEngine riskRuleEngine,
                                    RiskDecisionRecorder riskDecisionRecorder,
                                    QuotaReservationService quotaReservationService,
                                    UserAccountAgeCache accountAgeCache,
                                    UserClient userClient,
                                    ProgramClient programClient,
                                    IdNumberHasher idNumberHasher,
                                    TicketProperties properties) {
        this.quotaRepository = quotaRepository;
        this.purchaseRuleRepository = purchaseRuleRepository;
        this.riskRuleRepository = riskRuleRepository;
        this.riskBlacklistRepository = riskBlacklistRepository;
        this.riskDecisionRepository = riskDecisionRepository;
        this.riskRuleEngine = riskRuleEngine;
        this.riskDecisionRecorder = riskDecisionRecorder;
        this.quotaReservationService = quotaReservationService;
        this.accountAgeCache = accountAgeCache;
        this.userClient = userClient;
        this.programClient = programClient;
        this.idNumberHasher = idNumberHasher;
        this.properties = properties;
    }

    public PurchaseAdmissionResult admit(PurchaseAdmissionCommand command) {
        String orderNumber = command.orderNumber().trim();
        List<QuotaHolder> existing = quotaRepository.findByOrderNumber(orderNumber);
        if (!existing.isEmpty()) {
            return existingResult(orderNumber, existing, command.expireAt());
        }
        List<Identity> identities = prepareIdentities(command);
        LocalDateTime now = LocalDateTime.now();
        if (command.expireAt() == null || !command.expireAt().isAfter(now)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "额度预占的过期时间必须晚于当前时间");
        }
        Long showTimeId = resolveShowTimeId(command);
        PurchaseRule rule = purchaseRuleRepository.findByProgramId(command.programId()).orElse(null);
        int maxPerAccount = effective(rule == null ? null : rule.maxPerAccount(),
                properties.getQuota().getMaxPerAccount());
        int maxPerId = effective(rule == null ? null : rule.maxPerId(), properties.getQuota().getMaxPerId());
        if (command.quantity() > maxPerAccount) {
            throw new BusinessException(ResultCode.TICKET_QUOTA_EXCEEDED,
                    "每账号每场最多购买 " + maxPerAccount + " 张，请调整数量后重试");
        }
        String deviceHash = deviceHash(command.deviceId());
        List<String> idHashes = identities.stream().map(Identity::idHash).sorted().toList();
        String blacklistReason = blacklistReason(command, deviceHash, identities, now);
        Integer accountAgeDays = accountAgeDays(command.userId(), now);
        RiskFacts facts = new RiskFacts(command.quantity(), accountAgeDays, idHashes, blacklistReason);
        RiskFactSource factSource = factSource(command, deviceHash, now);
        RiskEvaluation evaluation = riskRuleEngine.evaluate(riskRuleRepository.findEnabled(), facts, factSource);

        String decision = evaluation.decision();
        boolean captchaVerified = false;
        if (RiskEvaluation.REJECT.equals(decision)) {
            riskDecisionRecorder.record(orderNumber, command.userId(), RiskEvaluation.REJECT, evaluation.hits(),
                    command.clientIp(), deviceHash, false);
            throw new BusinessException(ResultCode.TICKET_RISK_REJECTED);
        }
        if (RiskEvaluation.CHALLENGE.equals(decision)) {
            if (!StringUtils.hasText(command.captchaId()) || !StringUtils.hasText(command.captchaCode())) {
                riskDecisionRecorder.record(orderNumber, command.userId(), RiskEvaluation.CHALLENGE,
                        evaluation.hits(), command.clientIp(), deviceHash, false);
                throw new BusinessException(ResultCode.TICKET_RISK_CHALLENGE_REQUIRED);
            }
            boolean passed = Boolean.TRUE.equals(RemoteResults.requireSuccess(userClient.verifyCaptcha(
                    new CaptchaVerifyCommand(command.captchaId().trim(), command.captchaCode().trim()))));
            if (!passed) {
                riskDecisionRecorder.record(orderNumber, command.userId(), RiskEvaluation.CHALLENGE,
                        evaluation.hits(), command.clientIp(), deviceHash, false);
                throw new BusinessException(ResultCode.CAPTCHA_ERROR, "验证码错误或已过期，请重新获取");
            }
            captchaVerified = true;
            decision = RiskEvaluation.ALLOW;
        }
        RiskDecisionLog decisionLog = riskDecisionRecorder.buildLog(orderNumber, command.userId(), decision,
                evaluation.hits(), command.clientIp(), deviceHash, captchaVerified);

        LocalDateTime expireAt = command.expireAt().plusMinutes(properties.getQuota().getReservationGraceMinutes());
        List<QuotaHolder> holders = identities.stream().
                map(identity -> new QuotaHolder(SnowflakeIdGenerator.getInstance().nextId(), orderNumber,
                        identity.ticketUserId(), command.userId(), command.programId(), showTimeId,
                        identity.name(), identity.idType(), identity.last4(), identity.idHash(),
                        QuotaHolder.STATE_HELD, expireAt)).
                toList();
        try {
            quotaReservationService.reserve(command.userId(), command.quantity(), showTimeId, holders,
                    maxPerAccount, maxPerId, decisionLog);
        } catch (DuplicateKeyException e) {
            riskDecisionRecorder.record(decisionLog);
            List<QuotaHolder> raced = quotaRepository.findByOrderNumber(orderNumber);
            if (raced.isEmpty()) {
                throw e;
            }
            return existingResult(orderNumber, raced, command.expireAt());
        } catch (BusinessException e) {
            // 额度预占失败回滚了主事务，但风控决策审计必须保留，改用独立事务补记。
            riskDecisionRecorder.record(decisionLog);
            throw e;
        }
        return new PurchaseAdmissionResult(orderNumber, expireAt);
    }

    public void release(String orderNumber) {
        quotaReservationService.releaseHeld(orderNumber);
    }

    private PurchaseAdmissionResult existingResult(String orderNumber, List<QuotaHolder> holders,
                                                    LocalDateTime fallbackExpireAt) {
        boolean allReleased = holders.stream().allMatch(holder -> holder.state() == QuotaHolder.STATE_RELEASED);
        if (allReleased) {
            throw new BusinessException(ResultCode.CONFLICT, "该订单号的限购额度已释放，请重新下单");
        }
        LocalDateTime expireAt = holders.stream().
                map(QuotaHolder::expireAt).
                filter(Objects::nonNull).
                max(LocalDateTime::compareTo).
                orElse(fallbackExpireAt);
        return new PurchaseAdmissionResult(orderNumber, expireAt);
    }

    private List<Identity> prepareIdentities(PurchaseAdmissionCommand command) {
        List<PurchaseTicketUser> ticketUsers = command.ticketUsers();
        if (ticketUsers.size() != command.quantity()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "购票人数量必须与购票数量一致");
        }
        Set<Long> ticketUserIds = new HashSet<>();
        Set<String> normalizedIds = new HashSet<>();
        List<Identity> identities = new ArrayList<>(ticketUsers.size());
        for (PurchaseTicketUser ticketUser : ticketUsers) {
            if (ticketUser == null || !StringUtils.hasText(ticketUser.idNumber()) || ticketUser.ticketUserId() == null) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "购票人实名信息不完整");
            }
            if (!ticketUserIds.add(ticketUser.ticketUserId())) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "购票人不能重复");
            }
            String normalizedId = IdNumberHasher.normalize(ticketUser.idNumber());
            if (!normalizedIds.add(normalizedId)) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "同一订单内观演人证件号不能重复");
            }
            if (!StringUtils.hasText(ticketUser.name())) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "观演人姓名不能为空");
            }
            identities.add(new Identity(ticketUser.ticketUserId(), ticketUser.name().trim(),
                    ticketUser.idType() == null ? 1 : ticketUser.idType(),
                    IdNumberHasher.last4(ticketUser.idNumber()),
                    idNumberHasher.hash(ticketUser.idNumber())));
        }
        return identities;
    }

    private Long resolveShowTimeId(PurchaseAdmissionCommand command) {
        if (command.showTimeId() != null) {
            return command.showTimeId();
        }
        List<TicketCategoryDTO> categories = RemoteResults.requireSuccess(
                programClient.listCategories(command.programId()));
        if (categories == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "票档不存在或不属于该节目");
        }
        return categories.stream().
                filter(category -> Objects.equals(category.id(), command.categoryId())).
                map(TicketCategoryDTO::showTimeId).
                filter(Objects::nonNull).
                findFirst().
                orElseThrow(() -> new BusinessException(ResultCode.PARAM_ERROR, "票档不存在或不属于该节目"));
    }

    private Integer accountAgeDays(Long userId, LocalDateTime now) {
        LocalDateTime createTime = accountAgeCache.getUserCreateTime(userId, now).orElseGet(() -> {
            UserDTO user = RemoteResults.requireSuccess(userClient.getUser(userId));
            if (user == null || user.createTime() == null) {
                return null;
            }
            accountAgeCache.put(userId, user.createTime(), now);
            return user.createTime();
        });
        if (createTime == null) {
            return null;
        }
        long days = ChronoUnit.DAYS.between(createTime, now);
        return (int) Math.max(0, days);
    }

    private String deviceHash(String deviceId) {
        return StringUtils.hasText(deviceId) ? com.ticket.ticket.domain.service.HashSupport.sha256Hex(deviceId.trim()) : null;
    }

    private String blacklistReason(PurchaseAdmissionCommand command, String deviceHash,
                                   List<Identity> identities, LocalDateTime now) {
        List<RiskBlacklistRepository.Subject> subjects = new ArrayList<>();
        subjects.add(new RiskBlacklistRepository.Subject(RiskBlacklist.TYPE_USER, String.valueOf(command.userId())));
        if (StringUtils.hasText(command.clientIp())) {
            subjects.add(new RiskBlacklistRepository.Subject(RiskBlacklist.TYPE_IP, command.clientIp().trim()));
        }
        if (deviceHash != null) {
            subjects.add(new RiskBlacklistRepository.Subject(RiskBlacklist.TYPE_DEVICE, deviceHash));
        }
        for (Identity identity : identities) {
            subjects.add(new RiskBlacklistRepository.Subject(RiskBlacklist.TYPE_ID, identity.idHash()));
        }
        var active = riskBlacklistRepository.findActive(subjects, now);
        if (active.isEmpty()) {
            return null;
        }
        String reason = active.get().reason();
        return StringUtils.hasText(reason) ? "命中黑名单：" + reason : "命中黑名单";
    }

    private RiskFactSource factSource(PurchaseAdmissionCommand command, String deviceHash, LocalDateTime now) {
        return new RiskFactSource() {
            @Override
            public int ipAttempts(int windowMinutes) {
                if (!StringUtils.hasText(command.clientIp())) {
                    return 1;
                }
                return riskDecisionRepository.countByClientIpSince(command.clientIp().trim(),
                        now.minusMinutes(windowMinutes)) + 1;
            }

            @Override
            public int deviceAccounts(int windowHours) {
                if (deviceHash == null) {
                    return 1;
                }
                return riskDecisionRepository.countDistinctUsersByDeviceSince(deviceHash, command.userId(),
                        now.minusHours(windowHours));
            }

            @Override
            public int idAccounts(List<String> idHashes, int windowHours) {
                if (idHashes == null || idHashes.isEmpty()) {
                    return 1;
                }
                int max = 1;
                for (String idHash : new LinkedHashSet<>(idHashes)) {
                    max = Math.max(max, quotaRepository.countDistinctUsersByIdHashSince(idHash, command.userId(),
                            now.minusHours(windowHours)));
                }
                return max;
            }
        };
    }

    private int effective(Integer override, int fallback) {
        return override == null || override <= 0 ? fallback : override;
    }

    private record Identity(Long ticketUserId, String name, Integer idType, String last4, String idHash) {
    }
}
