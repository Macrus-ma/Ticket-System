package com.ticket.agent.ai;

import com.ticket.agent.enums.AssistantType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ToolObservationExtractorTest {

    @Test
    @DisplayName("下单成功文本抽取订单号与金额，且不把订单号误抽为票码")
    void extractsOrderNumberAndAmountFromSuccessResponse() {
        ToolObservation observation = ToolObservationExtractor.extract("createOrder",
                "下单成功！订单号：ORD-9001-001，节目：测试演出，金额：680.00 元，状态：已支付。");

        assertThat(observation.toolName()).isEqualTo("createOrder");
        assertThat(observation.outcome()).isEqualTo(ToolObservation.Outcome.SUCCESS);
        assertThat(observation.orderNumber()).isEqualTo("ORD-9001-001");
        assertThat(observation.amount()).isEqualTo("680.00");
        assertThat(observation.ticketCode()).isEmpty();
    }

    @Test
    @DisplayName("票面详情文本分别抽取票码、订单号与票价，不互相混淆")
    void extractsTicketCodeOrderNumberAndAmountFromTicketDetail() {
        ToolObservation observation = ToolObservationExtractor.extract("getTicketDetail",
                "票面详情：\n票码：TKT-9001-001\n订单号：ORD-9001-001\n票价：680.00 元\n状态：可入场");

        assertThat(observation.outcome()).isEqualTo(ToolObservation.Outcome.SUCCESS);
        assertThat(observation.ticketCode()).isEqualTo("TKT-9001-001");
        assertThat(observation.orderNumber()).isEqualTo("ORD-9001-001");
        assertThat(observation.amount()).isEqualTo("680.00");
    }

    @Test
    @DisplayName("退票试算优先抽取预计退款金额，并可从前缀识别 ORD-/TKT- 编号")
    void extractsExpectedRefundAmountAndPrefixedIdentifiers() {
        ToolObservation observation = ToolObservationExtractor.extract("getRefundQuote",
                "退票试算：\n- 手续费率：10%\n- 手续费：68.00 元\n- 预计退款：612.00 元\n"
                        + "关联 ORD-9001-001 / TKT-9001-001");

        assertThat(observation.outcome()).isEqualTo(ToolObservation.Outcome.SUCCESS);
        assertThat(observation.amount()).isEqualTo("612.00");
        assertThat(observation.orderNumber()).isEqualTo("ORD-9001-001");
        assertThat(observation.ticketCode()).isEqualTo("TKT-9001-001");
    }

    @Test
    @DisplayName("无任何编号和金额的响应返回空字段")
    void returnsEmptyFieldsWhenNothingExtractable() {
        ToolObservation observation = ToolObservationExtractor.extract("getProgramDetail",
                "节目详情：\n● 名称：测试演出");

        assertThat(observation.toolName()).isEqualTo("getProgramDetail");
        assertThat(observation.outcome()).isEqualTo(ToolObservation.Outcome.SUCCESS);
        assertThat(observation.orderNumber()).isEmpty();
        assertThat(observation.amount()).isEmpty();
        assertThat(observation.ticketCode()).isEmpty();
    }

    @Test
    @DisplayName("工具返回含失败字样时判定为失败")
    void marksFailureWhenResponseContainsFailure() {
        ToolObservation observation = ToolObservationExtractor.extract("createOrder",
                "下单失败：该票档库存不足。");

        assertThat(observation.outcome()).isEqualTo(ToolObservation.Outcome.FAILURE);
        assertThat(observation.orderNumber()).isEmpty();
        assertThat(observation.amount()).isEmpty();
        assertThat(observation.ticketCode()).isEmpty();
    }

    @Test
    @DisplayName("工具返回含结果未知或状态未知时判定为未知，仍抽取已返回的订单信息")
    void marksUnknownWhenResultOrStatusUnknown() {
        ToolObservation unknownResult = ToolObservationExtractor.extract("createOrder",
                "下单结果未知：请求可能已提交，请先在「我的订单」确认。\n"
                        + "最近一笔订单：\n● 订单号：ORD-9001-001\n● 金额：680.00 元");
        ToolObservation unknownStatus = ToolObservationExtractor.extract("getLatestOrder",
                "订单状态未知，请稍后刷新重试。");

        assertThat(unknownResult.outcome()).isEqualTo(ToolObservation.Outcome.UNKNOWN);
        assertThat(unknownResult.orderNumber()).isEqualTo("ORD-9001-001");
        assertThat(unknownResult.amount()).isEqualTo("680.00");
        assertThat(unknownStatus.outcome()).isEqualTo(ToolObservation.Outcome.UNKNOWN);
    }

    @Test
    @DisplayName("响应为空或空白时判定为未知且字段为空")
    void marksUnknownForBlankResponse() {
        ToolObservation nullResponse = ToolObservationExtractor.extract("getOrderDetail", null);
        ToolObservation blankResponse = ToolObservationExtractor.extract("getOrderDetail", "  \n\t ");

        assertThat(nullResponse).isEqualTo(new ToolObservation("getOrderDetail",
                ToolObservation.Outcome.UNKNOWN, "", "", ""));
        assertThat(blankResponse.outcome()).isEqualTo(ToolObservation.Outcome.UNKNOWN);
        assertThat(blankResponse.orderNumber()).isEmpty();
        assertThat(blankResponse.amount()).isEmpty();
        assertThat(blankResponse.ticketCode()).isEmpty();
    }

    @Test
    @DisplayName("JSON 工具契约可直接提取状态、订单号和金额")
    void extractsFromJsonContract() {
        ToolObservation observation = ToolObservationExtractor.extract("createOrder",
                "{\"ok\":true,\"tool\":\"createOrder\",\"status\":\"success\","
                        + "\"data\":{\"orderNumber\":\"ORD-9001-001\",\"amount\":\"680.00\"},"
                        + "\"message\":\"下单成功\",\"error\":\"\",\"constraints\":[]}");

        assertThat(observation.toolName()).isEqualTo("createOrder");
        assertThat(observation.outcome()).isEqualTo(ToolObservation.Outcome.SUCCESS);
        assertThat(observation.orderNumber()).isEqualTo("ORD-9001-001");
        assertThat(observation.amount()).isEqualTo("680.00");
    }

    @Test
    @DisplayName("工具名优先使用传入名称，名称缺失时回退读取响应前缀")
    void usesPassedToolNameFirst() {
        ToolObservation passed = ToolObservationExtractor.extract("createOrder",
                "工具 getOrderDetail 返回：\n订单号：ORD-9001-001");
        ToolObservation fallback = ToolObservationExtractor.extract(null,
                "工具 getOrderDetail 返回：\n订单号：ORD-9001-001");

        assertThat(passed.toolName()).isEqualTo("createOrder");
        assertThat(fallback.toolName()).isEqualTo("getOrderDetail");
    }

    @Test
    @DisplayName("观测记录构造器把 null 字段规范为空字符串")
    void normalizesNullFieldsToEmptyStrings() {
        ToolObservation observation = new ToolObservation(null, null, null, null, null);

        assertThat(observation.toolName()).isEmpty();
        assertThat(observation.outcome()).isEqualTo(ToolObservation.Outcome.UNKNOWN);
        assertThat(observation.orderNumber()).isEmpty();
        assertThat(observation.amount()).isEmpty();
        assertThat(observation.ticketCode()).isEmpty();
    }

    @Test
    @DisplayName("AiCallContext 忽略 null 元素并返回不可变的观测副本")
    void keepsImmutableSnapshotOfObservations() {
        AiCallContext context = new AiCallContext(1L, "chat-1", "trace-1",
                AssistantType.ASSISTANT, "model", 3);
        ToolObservation first = new ToolObservation("getOrderDetail", ToolObservation.Outcome.SUCCESS,
                "ORD-9001-001", "680.00", "");
        ToolObservation second = new ToolObservation("getTicketDetail", ToolObservation.Outcome.SUCCESS,
                "ORD-9001-001", "680.00", "TKT-9001-001");

        context.observeToolObservations(null);
        context.observeToolObservations(List.of());
        context.observeToolObservations(new ArrayList<>(Arrays.asList(first, null, second)));

        List<ToolObservation> snapshot = context.toolObservations();
        assertThat(snapshot).containsExactly(first, second);

        context.observeToolObservations(List.of(new ToolObservation("createOrder",
                ToolObservation.Outcome.FAILURE, "", "", "")));
        assertThat(snapshot).containsExactly(first, second);

        assertThatThrownBy(() -> snapshot.add(first)).isInstanceOf(UnsupportedOperationException.class);
    }
}
