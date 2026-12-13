package com.ticket.agent.service;

import com.ticket.agent.interfaces.dto.ModelInfoResponse;
import com.ticket.agent.interfaces.dto.RagSearchResponse;

import java.util.List;

public interface RagService {

    RagSearchResponse search(String query);

    List<ModelInfoResponse> models();
}
