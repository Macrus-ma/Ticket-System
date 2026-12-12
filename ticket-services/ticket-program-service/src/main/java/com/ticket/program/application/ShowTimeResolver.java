package com.ticket.program.application;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.program.domain.model.ProgramShowTime;
import com.ticket.program.domain.repository.ProgramShowTimeRepository;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

@Service
public class ShowTimeResolver {

    /** 场次启用状态（见 d_program_show_time.status 注释） */
    private static final int SHOW_TIME_STATUS_ENABLED = 1;

    private final ProgramShowTimeRepository showTimes;

    public ShowTimeResolver(ProgramShowTimeRepository showTimes) {
        this.showTimes = showTimes;
    }

    public ProgramShowTime resolve(Long programId, Long showTimeId) {
        if (showTimeId != null) {
            return showTimes.findById(showTimeId)
                    .filter(show -> Objects.equals(show.programId(), programId))
                    .filter(this::isOnSale)
                    .orElseThrow(() -> new BusinessException(ResultCode.PROGRAM_OFF_SALE, "场次不存在或已停售"));
        }
        List<ProgramShowTime> available = showTimes.findByProgramId(programId).stream()
                .filter(this::isOnSale)
                .toList();
        if (available.isEmpty()) {
            throw new BusinessException(ResultCode.PROGRAM_OFF_SALE, "节目没有可售场次");
        }
        if (available.size() != 1) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "请选择演出场次");
        }
        return available.getFirst();
    }

    private boolean isOnSale(ProgramShowTime show) {
        return Integer.valueOf(SHOW_TIME_STATUS_ENABLED).equals(show.status())
                && show.showTime().isAfter(LocalDateTime.now());
    }
}
