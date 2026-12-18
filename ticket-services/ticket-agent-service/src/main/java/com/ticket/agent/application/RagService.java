package com.ticket.agent.application;

import com.ticket.agent.interfaces.dto.ModelInfoResponse;
import com.ticket.agent.interfaces.dto.RagSearchResponse;

import java.util.List;

public interface RagService {

    RagSearchResponse search(String query);

    List<ModelInfoResponse> models();
}
