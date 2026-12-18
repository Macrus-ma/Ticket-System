package com.ticket.user.application;

import com.ticket.user.application.command.UpdateProfileCommand;
import com.ticket.user.domain.model.User;

public interface UserProfileService {

    User getCurrentUser();

    User updateCurrentProfile(UpdateProfileCommand command);

    User getById(Long id);

    User getByMobile(String mobile);
}
