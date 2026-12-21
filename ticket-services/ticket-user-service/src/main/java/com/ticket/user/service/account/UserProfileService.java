package com.ticket.user.service.account;

import com.ticket.user.dto.command.account.UpdateProfileCommand;
import com.ticket.user.entity.account.User;

public interface UserProfileService {

    User getCurrentUser();

    User updateCurrentProfile(UpdateProfileCommand command);

    User getById(Long id);

    User getByMobile(String mobile);
}
