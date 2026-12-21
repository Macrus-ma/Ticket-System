package com.ticket.agent.service;

import com.ticket.agent.vo.ModelInfoResponse;
import com.ticket.agent.vo.RagSearchResponse;

import java.util.List;

public interface RagService {

    RagSearchResponse search(String query);

    List<ModelInfoResponse> models();
}
