package com.ticket.agent.application;

import com.ticket.agent.interfaces.dto.IntentResponse;
import com.ticket.agent.interfaces.dto.RecommendResponse;

public interface StructuredService {

    IntentResponse recognizeIntent(String text, Long userId, String traceId);

    RecommendResponse recommend(String text, Long userId, String traceId);
}
