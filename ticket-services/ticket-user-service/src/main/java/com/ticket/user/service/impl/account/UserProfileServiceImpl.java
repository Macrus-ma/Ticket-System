package com.ticket.user.service.impl.account;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.NotFoundException;
import com.ticket.user.dto.command.account.UpdateProfileCommand;
import com.ticket.user.entity.account.User;
import com.ticket.user.repository.account.UserRepository;
import com.ticket.user.service.account.UserProfileService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 当前用户资料查询与更新。
 */
@Service
@RequiredArgsConstructor
public class UserProfileServiceImpl implements UserProfileService {

    private final UserRepository userRepository;

    @Override
    public User getCurrentUser() {
        return getById(UserContext.requireUserId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public User updateCurrentProfile(UpdateProfileCommand command) {
        Long userId = UserContext.requireUserId();
        User current = getById(userId);
        String nickName = command.nickName() == null ? current.nickName() : command.nickName().trim();
        String avatar = command.avatar() == null ? current.avatar() : command.avatar().trim();
        userRepository.updateProfile(userId, nickName, avatar);
        return new User(current.id(), current.mobile(), current.password(), nickName, avatar, current.email(),
                current.role(), current.status(), current.createTime());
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
