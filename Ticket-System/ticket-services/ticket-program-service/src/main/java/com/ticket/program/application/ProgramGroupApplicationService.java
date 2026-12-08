package com.ticket.program.application;

import com.ticket.api.program.dto.ProgramGroupDTO;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.program.application.command.ProgramGroupSaveCommand;
import com.ticket.program.domain.model.ProgramGroup;
import com.ticket.program.domain.repository.ProgramGroupRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * 节目分组用例：前台查启用分组，管理端增删改。
 * 分组是低频配置，管理端写入后直接读库、不加缓存，避免为一张小表引入缓存失效问题。
 */
@Service
public class ProgramGroupApplicationService {

    /** 分组状态：1 启用、0 停用（见 d_program_group.status 注释） */
    private static final int STATUS_ENABLED = 1;
    private static final int STATUS_DISABLED = 0;

    /** 与 d_program_group.name 的 VARCHAR(50) 对齐，避免超长在数据库层才报错 */
    private static final int NAME_MAX_LENGTH = 50;

    private final ProgramGroupRepository programGroupRepository;

    public ProgramGroupApplicationService(ProgramGroupRepository programGroupRepository) {
        this.programGroupRepository = programGroupRepository;
    }

    /** 前台：只返回启用分组，仓储已按 sort 升序 */
    public List<ProgramGroupDTO> listEnabledGroups() {
        return programGroupRepository.findAll().stream()
                .filter(group -> group.status() != null && group.status() == STATUS_ENABLED)
                .map(this::toDTO)
                .toList();
    }

    @Transactional
    public Long create(ProgramGroupSaveCommand command) {
        validateCommand(command);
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
    public void update(Long groupId, ProgramGroupSaveCommand command) {
        requireId(groupId, "分组ID不能为空");
        validateCommand(command);
        ProgramGroup existing = programGroupRepository.findById(groupId)
                .orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "节目分组不存在或已被删除"));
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
    public void changeStatus(Long groupId, Integer status) {
        requireId(groupId, "分组ID不能为空");
        validateStatus(status);
        if (!programGroupRepository.updateStatus(groupId, status)) {
            throw new BusinessException(ResultCode.NOT_FOUND, "节目分组不存在或已被删除");
        }
    }

    @Transactional
    public void delete(Long groupId) {
        requireId(groupId, "分组ID不能为空");
        if (!programGroupRepository.deleteById(groupId)) {
            throw new BusinessException(ResultCode.NOT_FOUND, "节目分组不存在或已被删除");
        }
    }

    private void validateCommand(ProgramGroupSaveCommand command) {
        if (command == null || !StringUtils.hasText(command.name())) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "分组名称不能为空");
        }
        if (command.name().trim().length() > NAME_MAX_LENGTH) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "分组名称不能超过 50 字");
        }
    }

    private void validateStatus(Integer status) {
        if (status == null || (status != STATUS_ENABLED && status != STATUS_DISABLED)) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "分组状态只支持 1 启用 / 0 停用");
        }
    }

    private void requireId(Long id, String message) {
        if (id == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, message);
        }
    }

    private ProgramGroupDTO toDTO(ProgramGroup group) {
        return new ProgramGroupDTO(group.id(), group.name(), group.sort(), group.status());
    }
}
