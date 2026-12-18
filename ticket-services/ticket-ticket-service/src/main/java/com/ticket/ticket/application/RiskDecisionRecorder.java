package com.ticket.ticket.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.ticket.domain.model.RiskDecisionLog;
import com.ticket.ticket.domain.repository.RiskDecisionRepository;
import com.ticket.ticket.domain.service.RiskHit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 风控决策审计记录。使用独立事务，保证后续额度校验失败或业务异常时决策记录仍然保留。
 */
@Service
public class RiskDecisionRecorder {

    private final RiskDecisionRepository decisions;
    private final ObjectMapper objectMapper;

    public RiskDecisionRecorder(RiskDecisionRepository decisions, ObjectMapper objectMapper) {
        this.decisions = decisions;
        this.objectMapper = objectMapper;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void record(String orderNumber, Long userId, String decision, List<RiskHit> hits,
                       String clientIp, String deviceHash, boolean captchaVerified) {
        String hitsJson;
        try {
            hitsJson = objectMapper.writeValueAsString(hits);
        } catch (JsonProcessingException e) {
            // 命中明细只用于审计，序列化失败不能反过来阻断业务，降级为空数组并保留决策本身
            hitsJson = "[]";
        }
        decisions.insert(new RiskDecisionLog(null, orderNumber, userId, decision, hitsJson,
                clientIp == null ? "" : clientIp.trim(), deviceHash, captchaVerified, LocalDateTime.now()));
    }
}
