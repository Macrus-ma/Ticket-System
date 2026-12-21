package com.ticket.agent.service;

import com.ticket.agent.vo.ConversationStatResponse;
import com.ticket.agent.vo.RagStatusResponse;
import com.ticket.agent.vo.TodayStatsResponse;
import com.ticket.agent.vo.TraceResponse;

import java.util.List;
import java.util.Map;

public interface ObservabilityService {

    TodayStatsResponse today();

    List<TraceResponse> traces(Integer limit);

    List<ConversationStatResponse> conversations();

    Map<String, Object> mcpStatus();

    RagStatusResponse ragStatus();
}
