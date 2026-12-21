package com.ticket.notification.service.impl;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.spring.service.IService;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * 测试用仓储基类：只为让内存 Fake 专注覆写业务用到的方法，未覆写的 MyBatis-Plus 通用能力直接不支持。
 */
public abstract class NotificationTestRepositorySupport<T> implements IService<T> {

    @Override
    public boolean saveBatch(Collection<T> entityList, int batchSize) {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean saveOrUpdateBatch(Collection<T> entityList, int batchSize) {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean updateBatchById(Collection<T> entityList, int batchSize) {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean saveOrUpdate(T entity) {
        throw new UnsupportedOperationException();
    }

    @Override
    public T getOne(Wrapper<T> queryWrapper, boolean throwEx) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Optional<T> getOneOpt(Wrapper<T> queryWrapper, boolean throwEx) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Map<String, Object> getMap(Wrapper<T> queryWrapper) {
        throw new UnsupportedOperationException();
    }

    @Override
    public <V> V getObj(Wrapper<T> queryWrapper, Function<? super Object, V> mapper) {
        throw new UnsupportedOperationException();
    }

    @Override
    public BaseMapper<T> getBaseMapper() {
        throw new UnsupportedOperationException();
    }

    @Override
    public Class<T> getEntityClass() {
        throw new UnsupportedOperationException();
    }
}
