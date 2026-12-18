package com.ticket.program.application;

import com.ticket.api.program.dto.ProgramGroupDTO;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.program.application.command.ProgramGroupSaveCommand;
import com.ticket.program.domain.model.ProgramGroup;
import com.ticket.program.domain.repository.ProgramGroupRepository;
import com.ticket.program.application.ProgramGroupService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 节目分组用例：前台查启用分组，管理端增删改。
 * 分组是低频配置，管理端写入后直接读库、不加缓存，避免为一张小表引入缓存失效问题。
 * <p>字段级约束（名称非空、长度）已由入口 {@code @Valid} 校验，分组 ID 由 Controller 路径参数保证非空，
 * 这里只保留状态值域等业务规则，不重复判空。</p>
 */
@Service
public class ProgramGroupServiceImpl implements ProgramGroupService {

    /** 分组状态：1 启用、0 停用（见 d_program_group.status 注释） */
    private static final int STATUS_ENABLED = 1;
    private static final int STATUS_DISABLED = 0;

    private final ProgramGroupRepository programGroupRepository;

    public ProgramGroupServiceImpl(ProgramGroupRepository programGroupRepository) {
        this.programGroupRepository = programGroupRepository;
    }

    /** 前台：只返回启用分组，仓储已按 sort 升序 */
    @Override
    public List<ProgramGroupDTO> listEnabledGroups() {
        return programGroupRepository.findAll().stream().
                filter(group -> Integer.valueOf(STATUS_ENABLED).equals(group.status())).
                map(this::toDTO).
                toList();
    }

    @Transactional
    @Override
    public Long create(ProgramGroupSaveCommand command) {
        int status = command.status() == null ? STATUS_ENABLED : command.status();
        validateStatus(status);
        Long groupId = SnowflakeIdGenerator.getInstance().nextId();
        programGroupRepository.insert(new ProgramGroup(
                groupId,
                command.name().trim(),
                command.sort() == null ? 0 : command.sort(),
                status
        ));
        return groupId;
    }

    @Transactional
    @Override
    public void update(Long groupId, ProgramGroupSaveCommand command) {
        ProgramGroup existing = programGroupRepository.findById(groupId).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "节目分组不存在或已被删除"));
        int status = command.status() == null ? existing.status() : command.status();
        validateStatus(status);
        programGroupRepository.update(new ProgramGroup(
                groupId,
                command.name().trim(),
                command.sort() == null ? existing.sort() : command.sort(),
                status
        ));
    }

    @Transactional
    @Override
    public void changeStatus(Long groupId, Integer status) {
        validateStatus(status);
        if (!programGroupRepository.updateStatus(groupId, status)) {
            throw new BusinessException(ResultCode.NOT_FOUND, "节目分组不存在或已被删除");
        }
    }

    @Transactional
    @Override
    public void delete(Long groupId) {
        if (!programGroupRepository.deleteById(groupId)) {
            throw new BusinessException(ResultCode.NOT_FOUND, "节目分组不存在或已被删除");
        }
    }

    private void validateStatus(Integer status) {
        if (status == null || (status != STATUS_ENABLED && status != STATUS_DISABLED)) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "分组状态只支持 1 启用 / 0 停用");
        }
    }

    private ProgramGroupDTO toDTO(ProgramGroup group) {
        return new ProgramGroupDTO(group.id(), group.name(), group.sort(), group.status());
    }
}
