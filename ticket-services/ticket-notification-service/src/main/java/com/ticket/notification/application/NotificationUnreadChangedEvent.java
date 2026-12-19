package com.ticket.notification.application;

/**
 * 用户未读数变化事件。由写通知/标记已读的用例在事务内发布，
 * 广播器在事务提交后读取最新未读数，避免把未提交或已回滚的变化推给浏览器。
 */
public record NotificationUnreadChangedEvent(Long userId) {
}
