package com.ticket.agent.domain.tool;

import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.common.core.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TicketUserSelectionTest {

    private final TicketUserDTO first = new TicketUserDTO(1L, 9L, "张三", 1, null, null);
    private final TicketUserDTO second = new TicketUserDTO(2L, 9L, "李四", 1, null, null);
    private final List<TicketUserDTO> users = List.of(first, second);

    @Test
    @DisplayName("购票人按请求顺序精确匹配姓名")
    void matchesExactNamesInRequestOrder() {
        assertThat(TicketUserSelection.resolve(List.of(first), null, 1)).containsExactly(1L);
        assertThat(TicketUserSelection.resolve(users, "李四， 张三", 2)).containsExactly(2L, 1L);
        assertThat(TicketUserSelection.resolve(users, "张三、李四", 2)).containsExactly(1L, 2L);
    }

    @Test
    @DisplayName("重名、缺失、模糊或重复购票人都会被拒绝")
    void refusesAmbiguousMissingOrRepeatedBuyers() {
        var sameName = new TicketUserDTO(3L, 9L, "张三", 1, null, null);
        assertThatThrownBy(() -> TicketUserSelection.resolve(List.of(first, sameName), "张三", 1))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> TicketUserSelection.resolve(users, "张", 1))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> TicketUserSelection.resolve(users, null, 1))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> TicketUserSelection.resolve(users, "张三", 2))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> TicketUserSelection.resolve(users, "张三,张三", 2))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> TicketUserSelection.resolve(users, "张三,", 2))
                .isInstanceOf(BusinessException.class);
    }
}
