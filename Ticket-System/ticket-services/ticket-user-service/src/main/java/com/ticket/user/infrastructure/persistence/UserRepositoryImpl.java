package com.ticket.user.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.user.domain.model.User;
import com.ticket.user.domain.repository.UserRepository;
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

    public UserRepositoryImpl(UserMapper userMapper) {
        this.userMapper = userMapper;
    }

    @Override
    public Optional<User> findById(Long id) {
        return Optional.ofNullable(userMapper.selectById(id)).map(this::toDomain);
    }

    @Override
    public Optional<User> findByMobile(String mobile) {
        LambdaQueryWrapper<UserPO> wrapper = new LambdaQueryWrapper<UserPO>()
                .eq(UserPO::getMobile, mobile);
        return Optional.ofNullable(userMapper.selectOne(wrapper)).map(this::toDomain);
    }

    @Override
    public Optional<User> findByEmail(String email) {
        LambdaQueryWrapper<UserPO> wrapper = new LambdaQueryWrapper<UserPO>()
                .eq(UserPO::getEmail, email);
        return Optional.ofNullable(userMapper.selectOne(wrapper)).map(this::toDomain);
    }

    @Override
    public boolean existsByMobile(String mobile) {
        Long count = userMapper.selectCount(new LambdaQueryWrapper<UserPO>().eq(UserPO::getMobile, mobile));
        return count != null && count > 0;
    }

    @Override
    public boolean existsByEmail(String email) {
        Long count = userMapper.selectCount(new LambdaQueryWrapper<UserPO>().eq(UserPO::getEmail, email));
        return count != null && count > 0;
    }

    @Override
    public void save(User user) {
        UserPO po = new UserPO();
        po.setId(user.id());
        po.setMobile(user.mobile());
        po.setPassword(user.password());
        po.setNickName(user.nickName());
        po.setAvatar(user.avatar());
        po.setEmail(user.email());
        po.setRole(user.role());
        po.setStatus(user.status());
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

    private User toDomain(UserPO po) {
        return new User(
                po.getId(),
                po.getMobile(),
                po.getPassword(),
                po.getNickName(),
                po.getAvatar(),
                po.getEmail(),
                po.getRole(),
                po.getStatus());
    }
}
