package com.ticket.agent.service;

import com.ticket.agent.vo.PreferenceResponse;

import java.util.List;

public interface UserPreferenceService {

    List<PreferenceResponse> list(Long userId);

    PreferenceResponse add(Long userId, String content);

    void delete(Long userId, String preferenceId);
}
