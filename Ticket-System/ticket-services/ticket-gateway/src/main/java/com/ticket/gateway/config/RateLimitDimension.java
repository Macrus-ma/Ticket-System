package com.ticket.gateway.config;

/**
 * 限流维度。
 * <p>
 * {@link #USER}：按登录用户维度（网关注入 X-User-Id 后生效）；
 * {@link #IP}：按客户端 IP 维度，用于登录/注册等匿名接口；
 * {@link #AUTO}：已登录按用户、未登录按 IP，适合需要同时覆盖两类流量的路径。
 * </p>
 */
public enum RateLimitDimension {

    USER,

    IP,

    AUTO
}
