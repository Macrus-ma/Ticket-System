package com.ticket.ticket.domain.service;

import java.util.List;

/**
 * 风控规则求值所需的事实查询。窗口由各规则自己的参数决定，查询方必须按窗口查询。
 * 计数均包含当前这次下单（即当前账号与本次请求），这样规则里的阈值可以直接按“达到/超过”比较。
 */
public interface RiskFactSource {

    /** 同一 IP 在窗口内（含当前下单）的下单请求数 */
    int ipAttempts(int windowMinutes);

    /** 同一设备在窗口内关联的账号数（含当前账号） */
    int deviceAccounts(int windowHours);

    /** 给定证件在窗口内关联的账号数（取关联最多的证件，含当前账号） */
    int idAccounts(List<String> idHashes, int windowHours);
}
