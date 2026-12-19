package com.ticket.notification.infrastructure.user;

import com.ticket.api.user.client.UserClient;
import com.ticket.api.user.dto.UserContactDTO;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.notification.application.port.UserContactProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class UserServiceContactProvider implements UserContactProvider {

    private final UserClient userClient;

    @Override
    public UserContactDTO getContact(Long userId) {
        return RemoteResults.requireSuccess(userClient.getUserContact(userId));
    }
}
