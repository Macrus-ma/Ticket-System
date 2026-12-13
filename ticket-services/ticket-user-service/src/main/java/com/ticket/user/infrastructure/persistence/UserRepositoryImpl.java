package com.ticket.user.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.user.domain.model.User;
import com.ticket.user.domain.repository.UserRepository;
import com.ticket.user.infrastructure.persistence.converter.UserConverter;
import com.ticket.user.infrastructure.persistence.mapper.UserMapper;
import com.ticket.user.infrastructure.persistence.po.UserPO;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/**
 * 用户仓储实现：PO 与领域模型相互转换，领域层不感知 MyBatis-Plus。
 */
@Repository
public class UserRepositoryImpl implements UserRepository {

    private final UserMapper userMapper;
    private final UserConverter userConverter;

    public UserRepositoryImpl(UserMapper userMapper, UserConverter userConverter) {
        this.userMapper = userMapper;
        this.userConverter = userConverter;
    }

    @Override
    public Optional<User> findById(Long id) {
        return Optional.ofNullable(userMapper.selectById(id)).map(userConverter::toDomain);
    }

    @Override
    public Optional<User> lockById(Long id) {
        return Optional.ofNullable(userMapper.lockById(id)).map(userConverter::toDomain);
    }

    @Override
    public void updatePassword(Long id, String encodedPassword) {
        UserPO change = new UserPO();
        change.setId(id);
        change.setPassword(encodedPassword);
        userMapper.updateById(change);
    }

    @Override
    public void updateStatus(Long id, int status) {
        UserPO change = new UserPO();
        change.setId(id);
        change.setStatus(status);
        userMapper.updateById(change);
    }

    @Override
    public Optional<User> findByMobile(String mobile) {
        LambdaQueryWrapper<UserPO> wrapper = new LambdaQueryWrapper<UserPO>().
                eq(UserPO::getMobile, mobile);
        return Optional.ofNullable(userMapper.selectOne(wrapper)).map(userConverter::toDomain);
    }

    @Override
    public Optional<User> findByEmail(String email) {
        LambdaQueryWrapper<UserPO> wrapper = new LambdaQueryWrapper<UserPO>().
                eq(UserPO::getEmail, email);
        return Optional.ofNullable(userMapper.selectOne(wrapper)).map(userConverter::toDomain);
    }

    @Override
    public boolean existsByMobile(String mobile) {
        return userMapper.exists(new LambdaQueryWrapper<UserPO>().eq(UserPO::getMobile, mobile));
    }

    @Override
    public boolean existsByEmail(String email) {
        return userMapper.exists(new LambdaQueryWrapper<UserPO>().eq(UserPO::getEmail, email));
    }

    @Override
    public void save(User user) {
        UserPO po = userConverter.toPO(user);
        userMapper.insert(po);
    }

    @Override
    public void updateProfile(Long id, String nickName, String avatar) {
        // 用实体更新而不是 UpdateWrapper，才能触发 BasePO 的 update_time 自动填充
        UserPO po = new UserPO();
        po.setId(id);
        po.setNickName(nickName);
        po.setAvatar(avatar);
        userMapper.updateById(po);
    }
}
