package com.ticket.trade.service.impl.ticket;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.trade.entity.ticket.RiskDecisionLog;
import com.ticket.trade.repository.ticket.RiskDecisionRepository;
import com.ticket.trade.rule.ticket.RiskHit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 风控决策审计记录。使用独立事务，保证后续额度校验失败或业务异常时决策记录仍然保留。
 */
@Service
@RequiredArgsConstructor
public class RiskDecisionRecorder {

    private final RiskDecisionRepository riskDecisionRepository;
    private final ObjectMapper objectMapper;

    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void record(String orderNumber, Long userId, String decision, List<RiskHit> hits,
                       String clientIp, String deviceHash, boolean captchaVerified) {
        riskDecisionRepository.save(buildLog(orderNumber, userId, decision, hits, clientIp, deviceHash, captchaVerified));
    }

    public RiskDecisionLog buildLog(String orderNumber, Long userId, String decision, List<RiskHit> hits,
                                    String clientIp, String deviceHash, boolean captchaVerified) {
        String hitsJson;
        try {
            hitsJson = objectMapper.writeValueAsString(hits);
        } catch (JsonProcessingException e) {
            // 命中明细只用于审计，序列化失败不能反过来阻断业务，降级为空数组并保留决策本身
            hitsJson = "[]";
        }
        return RiskDecisionLog.builder().
                orderNumber(orderNumber).
                userId(userId).
                decision(decision).
                ruleHits(hitsJson).
                clientIp(clientIp == null ? "" : clientIp.trim()).
                deviceHash(deviceHash).
                captchaVerified(captchaVerified).
                createTime(LocalDateTime.now()).
                build();
    }

    /** 加入调用方已有事务；成功路径与额度预占同提交，避免每次下单多开一个连接和提交。 */
    public void insert(RiskDecisionLog log) {
        riskDecisionRepository.save(log);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void record(RiskDecisionLog log) {
        riskDecisionRepository.save(log);
    }
}
