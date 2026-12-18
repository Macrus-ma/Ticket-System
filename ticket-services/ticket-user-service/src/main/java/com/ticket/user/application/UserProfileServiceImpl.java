package com.ticket.user.application;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.NotFoundException;
import com.ticket.user.application.command.UpdateProfileCommand;
import com.ticket.user.domain.model.User;
import com.ticket.user.domain.repository.UserRepository;
import com.ticket.user.application.UserProfileService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 当前用户资料查询与更新。
 */
@Service
public class UserProfileServiceImpl implements UserProfileService {

    private final UserRepository userRepository;

    public UserProfileServiceImpl(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Override
    public User getCurrentUser() {
        return getById(UserContext.requireUserId());
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public User updateCurrentProfile(UpdateProfileCommand command) {
        Long userId = UserContext.requireUserId();
        User current = getById(userId);
        String nickName = command.nickName() == null ? current.nickName() : command.nickName().trim();
        String avatar = command.avatar() == null ? current.avatar() : command.avatar().trim();
        userRepository.updateProfile(userId, nickName, avatar);
        return current.withProfile(nickName, avatar);
    }

    /** 内部接口：按 ID 查询（服务间调用不依赖登录态） */
    @Override
    public User getById(Long id) {
        return userRepository.findById(id).
                orElseThrow(() -> new NotFoundException(ResultCode.USER_NOT_FOUND));
    }

    /** 内部接口：按手机号查询 */
    @Override
    public User getByMobile(String mobile) {
        return userRepository.findByMobile(mobile).
                orElseThrow(() -> new NotFoundException(ResultCode.USER_NOT_FOUND));
    }
}
