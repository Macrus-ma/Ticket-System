package com.ticket.agent.infrastructure.persistence;

import com.ticket.agent.domain.model.OperationLog;
import com.ticket.agent.domain.repository.OperationLogRepository;
import com.ticket.agent.infrastructure.persistence.mapper.OperationLogMapper;
import com.ticket.agent.infrastructure.persistence.po.OperationLogPO;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * 操作日志仓储实现。limit 在应用层收敛，避免模型传入超大值拖垮数据库。
 */
@Repository
public class OperationLogRepositoryImpl implements OperationLogRepository {

    private final OperationLogMapper operationLogMapper;

    public OperationLogRepositoryImpl(OperationLogMapper operationLogMapper) {
        this.operationLogMapper = operationLogMapper;
    }

    @Override
    public List<OperationLog> search(String keyword, String level, String traceId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        return operationLogMapper.searchLogs(trimToNull(keyword), trimToNull(level), trimToNull(traceId), safeLimit)
                .stream()
                .map(this::toDomain)
                .toList();
    }

    @Override
    public void save(OperationLog operationLog) {
        OperationLogPO po = new OperationLogPO();
        po.setId(operationLog.id() == null ? SnowflakeIdGenerator.getInstance().nextId() : operationLog.id());
        po.setServiceName(operationLog.serviceName());
        po.setLevel(operationLog.level());
        po.setLogger(operationLog.logger());
        po.setTraceId(operationLog.traceId() == null ? "" : operationLog.traceId());
        po.setUserId(operationLog.userId());
        po.setMessage(operationLog.message());
        // create_time/update_time/deleted 由 AuditMetaObjectHandler 在 insert 时统一填充
        operationLogMapper.insert(po);
    }

    private OperationLog toDomain(OperationLogPO po) {
        return new OperationLog(po.getId(), po.getServiceName(), po.getLevel(), po.getLogger(), po.getTraceId(),
                po.getUserId(), po.getMessage(), po.getCreateTime());
    }

    private String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
