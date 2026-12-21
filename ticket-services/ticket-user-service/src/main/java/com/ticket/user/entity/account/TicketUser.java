package com.ticket.user.entity.account;

/**
 * 购票人领域模型。
 * <p>
 * idNumber 是解密后的明文，只在服务内部（内部接口/下单快照）使用；对外展示一律使用 idMasked，
 * 避免明文证件号出现在列表响应或日志里。
 *
 * @param id       雪花 ID
 * @param userId   所属用户
 * @param name     姓名
 * @param idType   1 身份证、2 护照、3 港澳通行证
 * @param idNumber 证件号明文（落库前由仓储加密）
 * @param idMasked 脱敏证件号
 * @param mobile   联系手机号
 */
public record TicketUser(
        Long id,
        Long userId,
        String name,
        Integer idType,
        String idNumber,
        String idMasked,
        String mobile
) {
}
