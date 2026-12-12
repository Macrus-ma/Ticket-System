package com.ticket.agent.interfaces.dto;

/**
 * 可用模型清单项。
 *
 * @param id        请求里 model 字段应传的值
 * @param model     厂商侧模型名
 * @param defaultModel 是否默认模型
 * @param available 是否配置了 Key（false 时选中会回退默认模型）
 */
public record ModelInfoResponse(String id, String model, boolean defaultModel, boolean available) {
}
