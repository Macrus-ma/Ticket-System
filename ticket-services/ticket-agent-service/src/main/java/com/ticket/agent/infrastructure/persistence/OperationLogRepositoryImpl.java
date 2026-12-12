package com.ticket.agent.infrastructure.persistence;

import com.ticket.agent.domain.model.OperationLog;
import com.ticket.agent.domain.repository.OperationLogRepository;
import com.ticket.agent.infrastructure.persistence.converter.OperationLogConverter;
import com.ticket.agent.infrastructure.persistence.mapper.OperationLogMapper;
import com.ticket.agent.infrastructure.persistence.po.OperationLogPO;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * 操作日志仓储实现。limit 在应用层收敛，避免模型传入超大值拖垮数据库。
 */
@Repository
public class OperationLogRepositoryImpl implements OperationLogRepository {

    private final OperationLogMapper operationLogMapper;
    private final OperationLogConverter operationLogConverter;

    public OperationLogRepositoryImpl(OperationLogMapper operationLogMapper, OperationLogConverter operationLogConverter) {
        this.operationLogMapper = operationLogMapper;
        this.operationLogConverter = operationLogConverter;
    }

    @Override
    public List<OperationLog> search(String keyword, String level, String traceId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        // 空白条件的归一化（trim / 空串视为不过滤）已收敛在 Mapper 的 eq(condition, ...) 内
        return operationLogMapper.searchLogs(keyword, level, traceId, safeLimit)
                .stream()
                .map(operationLogConverter::toDomain)
                .toList();
    }

    @Override
    public void save(OperationLog operationLog) {
        OperationLogPO po = operationLogConverter.toPO(operationLog);
        // create_time/update_time/deleted 由 AuditMetaObjectHandler 在 insert 时统一填充
        operationLogMapper.insert(po);
    }
}
