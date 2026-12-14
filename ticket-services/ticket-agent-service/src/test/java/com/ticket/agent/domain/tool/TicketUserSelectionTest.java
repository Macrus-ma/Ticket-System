package com.ticket.agent.domain.tool;

import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.common.core.exception.BusinessException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TicketUserSelectionTest {

    private final TicketUserDTO first = new TicketUserDTO(1L, 9L, "张三", 1, null, null);
    private final TicketUserDTO second = new TicketUserDTO(2L, 9L, "李四", 1, null, null);
    private final List<TicketUserDTO> users = List.of(first, second);

    @Test
    void matchesExactNamesInRequestOrder() {
        assertEquals(List.of(1L), TicketUserSelection.resolve(List.of(first), null, 1));
        assertEquals(List.of(2L, 1L), TicketUserSelection.resolve(users, "李四， 张三", 2));
        assertEquals(List.of(1L, 2L), TicketUserSelection.resolve(users, "张三、李四", 2));
    }

    @Test
    void refusesAmbiguousMissingOrRepeatedBuyers() {
        var sameName = new TicketUserDTO(3L, 9L, "张三", 1, null, null);
        assertThrows(BusinessException.class, () -> TicketUserSelection.resolve(List.of(first, sameName), "张三", 1));
        assertThrows(BusinessException.class, () -> TicketUserSelection.resolve(users, "张", 1));
        assertThrows(BusinessException.class, () -> TicketUserSelection.resolve(users, null, 1));
        assertThrows(BusinessException.class, () -> TicketUserSelection.resolve(users, "张三", 2));
        assertThrows(BusinessException.class, () -> TicketUserSelection.resolve(users, "张三,张三", 2));
        assertThrows(BusinessException.class, () -> TicketUserSelection.resolve(users, "张三,", 2));
    }
}
