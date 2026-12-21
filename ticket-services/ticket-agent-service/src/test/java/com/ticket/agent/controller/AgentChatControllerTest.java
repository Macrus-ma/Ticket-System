package com.ticket.agent.controller;

import com.ticket.agent.dto.ChatRequest;
import com.ticket.agent.service.ChatConfirmationService;
import com.ticket.agent.service.ChatStreamService;
import com.ticket.agent.service.ChatSyncService;
import com.ticket.agent.service.ConversationService;
import com.ticket.agent.service.RagService;
import com.ticket.agent.vo.ChatSyncResponse;
import com.ticket.agent.vo.RagSearchResponse;
import com.ticket.common.core.context.CurrentUser;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.UnauthorizedException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentChatControllerTest {

    private final ChatSyncService sync = mock(ChatSyncService.class);
    private final ChatStreamService stream = mock(ChatStreamService.class);
    private final ChatConfirmationService confirmation = mock(ChatConfirmationService.class);
    private final ConversationService history = mock(ConversationService.class);
    private final RagService rag = mock(RagService.class);
    private final AgentChatController controller = new AgentChatController(sync, stream, confirmation, history, rag);
    private final ChatRequest request = new ChatRequest("agent", "chat", "查看订单", null);

    @AfterEach
    void clear() {
        UserContext.clear();
    }

    @Test
    void anonymousRequestsCannotReachChatOrConfirmationServices() {
        assertThrows(UnauthorizedException.class, () -> controller.chat(request));
        assertThrows(UnauthorizedException.class, () -> controller.chatSync(request));
        assertThrows(UnauthorizedException.class, () -> controller.approveConfirmation("id"));
        assertThrows(UnauthorizedException.class, () -> controller.rejectConfirmation("id"));
        verifyNoInteractions(sync, stream, confirmation);
    }

    @Test
    void routesTurnsAndDecisionsToSeparateContractsWithCurrentIdentity() {
        UserContext.set(new CurrentUser(12L, "USER", "trace", "session"));
        var answer = new ChatSyncResponse("chat", "确认订单", List.of());
        var events = new SseEmitter();
        var resumed = new SseEmitter();
        when(sync.syncChat(eq(request), eq(12L), anyString())).thenReturn(answer);
        when(stream.streamChat(eq(request), eq(12L), anyString())).thenReturn(events);
        when(confirmation.approveConfirmation(eq("pending"), eq(12L), anyString())).thenReturn(resumed);
        assertSame(answer, controller.chatSync(request).data());
        assertSame(events, controller.chat(request));
        assertSame(resumed, controller.approveConfirmation("pending"));
        assertEquals(0, controller.rejectConfirmation("other").code());
        verify(confirmation).rejectConfirmation("other", 12L);
        verifyNoInteractions(history, rag);
    }

    @Test
    void historyAndRetrievalStayIndependentOfModelExecution() {
        UserContext.set(new CurrentUser(7L, "USER", null, "s"));
        controller.listSessions();
        controller.listMessages("chat");
        controller.deleteSession("chat");
        verify(history).listSessions(7L);
        verify(history).listMessages("chat", 7L);
        verify(history).deleteSession("chat", 7L);
        var result = mock(RagSearchResponse.class);
        when(rag.search("退票")).thenReturn(result);
        assertSame(result, controller.ragSearch("退票").data());
        assertTrue(controller.models().data().isEmpty());
        verify(rag).models();
        verifyNoInteractions(sync, stream, confirmation);
    }
}
