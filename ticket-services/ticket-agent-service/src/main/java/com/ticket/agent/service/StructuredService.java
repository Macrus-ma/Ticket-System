package com.ticket.agent.service;

import com.ticket.agent.vo.IntentResponse;
import com.ticket.agent.vo.RecommendResponse;

public interface StructuredService {

    IntentResponse recognizeIntent(String text, Long userId, String traceId);

    RecommendResponse recommend(String text, Long userId, String traceId);
}
