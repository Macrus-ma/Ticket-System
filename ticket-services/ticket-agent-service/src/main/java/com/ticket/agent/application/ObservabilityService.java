package com.ticket.agent.application;

import com.ticket.agent.interfaces.dto.ConversationStatResponse;
import com.ticket.agent.interfaces.dto.RagStatusResponse;
import com.ticket.agent.interfaces.dto.TodayStatsResponse;
import com.ticket.agent.interfaces.dto.TraceResponse;

import java.util.List;
import java.util.Map;

public interface ObservabilityService {

    TodayStatsResponse today();

    List<TraceResponse> traces(Integer limit);

    List<ConversationStatResponse> conversations();

    Map<String, Object> mcpStatus();

    RagStatusResponse ragStatus();
}
