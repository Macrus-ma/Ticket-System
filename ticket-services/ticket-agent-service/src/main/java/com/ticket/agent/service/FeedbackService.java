package com.ticket.agent.service;

import com.ticket.agent.dto.FeedbackRequest;
import com.ticket.agent.vo.FeedbackCandidateResponse;
import com.ticket.agent.vo.FeedbackResponse;

import java.util.List;

public interface FeedbackService {

    FeedbackResponse submit(Long userId, FeedbackRequest request);

    List<FeedbackResponse> list(Long userId, Integer limit);

    List<FeedbackCandidateResponse> listCandidates(Long userId, boolean includeAllUsers, Integer limit);
}
