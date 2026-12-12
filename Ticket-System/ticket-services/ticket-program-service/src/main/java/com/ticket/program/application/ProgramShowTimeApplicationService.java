package com.ticket.program.application;

import com.ticket.api.program.dto.ShowTimeDTO;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.program.application.command.ProgramShowTimeSaveCommand;
import com.ticket.program.domain.model.ProgramShowTime;
import com.ticket.program.domain.repository.ProgramRepository;
import com.ticket.program.domain.repository.ProgramShowTimeRepository;
import com.ticket.program.domain.repository.TicketCategoryRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 演出场次用例：前台查节目启用场次，管理端增删改。
 *
 * <p>为什么场次表与节目主表的 show_time 并存：主表 d_program.show_time 已经被列表展示、排序、
 * 下单快照（订单里的 program_show_time）依赖，直接改成一对多会牵动下单链路；场次表只做增量能力，
 * 负责“一个节目多场演出”的展示与后续扩展（每场独立库存/座位），两者互不影响。
 * 管理端写入后直接读库、不加缓存，避免场次改动与节目详情缓存之间产生一致性问题。</p>
 */
@Service
public class ProgramShowTimeApplicationService {

    /** 场次状态：1 启用、0 停用（见 d_program_show_time.status 注释） */
    private static final int STATUS_ENABLED = 1;
    private static final int STATUS_DISABLED = 0;

    private final ProgramShowTimeRepository programShowTimeRepository;
    private final ProgramRepository programRepository;
    private final TicketCategoryRepository categories;

    public ProgramShowTimeApplicationService(ProgramShowTimeRepository programShowTimeRepository,
                                             ProgramRepository programRepository, TicketCategoryRepository categories) {
        this.programShowTimeRepository = programShowTimeRepository;
        this.programRepository = programRepository;
        this.categories = categories;
    }

    /** 前台：只返回启用场次，仓储已按开演时间升序 */
    public List<ShowTimeDTO> listEnabledShowTimes(Long programId) {
        requireId(programId, "节目ID不能为空");
        requireProgramExists(programId);
        return programShowTimeRepository.findByProgramId(programId).stream()
                .filter(showTime -> showTime.status() != null && showTime.status() == STATUS_ENABLED
                        && showTime.showTime().isAfter(LocalDateTime.now()))
                .map(this::toDTO)
                .toList();
    }

    @Transactional
    public Long create(Long programId, ProgramShowTimeSaveCommand command) {
        requireId(programId, "节目ID不能为空");
        requireProgramExists(programId);
        validateCommand(command);
        int status = command.status() == null ? STATUS_ENABLED : command.status();
        validateStatus(status);
        ensureShowTimeNotDuplicated(programId, command.showTime(), null);
        Long showTimeId = SnowflakeIdGenerator.getInstance().nextId();
        try {
            programShowTimeRepository.insert(new ProgramShowTime(
                    showTimeId,
                    programId,
                    command.showTime(),
                    status
            ));
        } catch (DuplicateKeyException e) {
            // uk_program_show 并发兜底：预检查与写入之间仍可能被其他请求插入同一时间
            throw new BusinessException(ResultCode.PARAM_INVALID, "该节目同一开演时间已存在场次");
        }
        if (command.categories() != null && !command.categories().isEmpty()) {
            try {
                categories.insertBatch(TicketCategoryFactory.build(programId, showTimeId, command.categories()));
            } catch (DuplicateKeyException e) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "同一场次下票档名称不能重复");
            }
        }
        return showTimeId;
    }

    @Transactional
    public void update(Long showTimeId, ProgramShowTimeSaveCommand command) {
        requireId(showTimeId, "场次ID不能为空");
        validateCommand(command);
        ProgramShowTime existing = programShowTimeRepository.findById(showTimeId)
                .orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "演出场次不存在或已被删除"));
        int status = command.status() == null ? existing.status() : command.status();
        validateStatus(status);
        // 场次所属节目不允许通过该接口变更：换节目等于新建场次，直接改会绕过节目侧校验
        ensureShowTimeNotDuplicated(existing.programId(), command.showTime(), showTimeId);
        try {
            programShowTimeRepository.update(new ProgramShowTime(
                    showTimeId,
                    existing.programId(),
                    command.showTime(),
                    status
            ));
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "该节目同一开演时间已存在场次");
        }
    }

    @Transactional
    public void delete(Long showTimeId) {
        requireId(showTimeId, "场次ID不能为空");
        if (!programShowTimeRepository.deleteById(showTimeId)) {
            throw new BusinessException(ResultCode.NOT_FOUND, "演出场次不存在或已被删除");
        }
    }

    private void requireProgramExists(Long programId) {
        // 场次是节目的从属数据，节目不存在时返回 404，避免给前端一个空列表造成误解
        if (programRepository.findById(programId).isEmpty()) {
            throw new BusinessException(ResultCode.PROGRAM_NOT_FOUND);
        }
    }

    /** ignoreShowTimeId 用于编辑场景：场次自身不算重复 */
    private void ensureShowTimeNotDuplicated(Long programId, LocalDateTime showTime, Long ignoreShowTimeId) {
        boolean duplicated = programShowTimeRepository.findByProgramId(programId).stream()
                .anyMatch(item -> item.showTime().equals(showTime)
                        && !item.id().equals(ignoreShowTimeId));
        if (duplicated) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "该节目同一开演时间已存在场次");
        }
    }

    private void validateCommand(ProgramShowTimeSaveCommand command) {
        if (command == null || command.showTime() == null) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "开演时间不能为空");
        }
    }

    private void validateStatus(Integer status) {
        if (status == null || (status != STATUS_ENABLED && status != STATUS_DISABLED)) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "场次状态只支持 1 启用 / 0 停用");
        }
    }

    private void requireId(Long id, String message) {
        if (id == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, message);
        }
    }

    private ShowTimeDTO toDTO(ProgramShowTime showTime) {
        return new ShowTimeDTO(showTime.id(), showTime.programId(), showTime.showTime(), showTime.status());
    }
}
