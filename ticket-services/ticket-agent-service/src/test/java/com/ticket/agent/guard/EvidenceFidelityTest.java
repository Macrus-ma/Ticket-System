package com.ticket.agent.guard;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class EvidenceFidelityTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("JSON 无损压缩保留数字字面量、key、错误和约束内容")
    void compactsJsonWithoutChangingProtectedContent() {
        String original = "{ \"ok\": true, \"tool\": \"createOrder\", \"status\": \"success\","
                + " \"data\": { \"orderNumber\": \"ORD-9001-001\", \"amount\": \"680.00\" },"
                + " \"message\": \"下单成功\\n订单号：ORD-9001-001\", \"error\": \"\","
                + " \"constraints\": [\"不要重复下单\"] }";

        String compacted = EvidenceFidelity.compact(original);

        assertThat(compacted.length()).isLessThan(original.length());
        assertThat(compacted).contains("\"amount\":\"680.00\"", "\"orderNumber\":\"ORD-9001-001\"",
                "\"constraints\":[\"不要重复下单\"]", "\"message\":\"下单成功\\n订单号：ORD-9001-001\"");
        assertThat(EvidenceFidelity.compact(compacted)).isEqualTo(compacted);
    }

    @Test
    @DisplayName("非 JSON 纯文本保持原文，不进行有损或空白压缩")
    void keepsPlainTextUnchanged() {
        String text = "  第一行  \n  第二行  \n金额：680.00";

        assertThat(EvidenceFidelity.compact(text)).isEqualTo(text);
    }

    @Test
    @DisplayName("超预算 JSON 契约优先保留信封和错误、订单号、金额并标记省略")
    void truncatesContractWithPriority() throws Exception {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderNumber", "ORD-9001-001");
        data.put("amount", "680.00");
        Map<String, Object> contract = new LinkedHashMap<>();
        contract.put("ok", true);
        contract.put("tool", "getOrderDetail");
        contract.put("status", "success");
        contract.put("data", data);
        contract.put("message", "普通说明".repeat(100) + "\n填充内容".repeat(200)
                + "\nERROR: 工具失败\n订单号：ORD-9001-001\n金额：680.00");
        contract.put("error", "");
        contract.put("constraints", List.of("不要重复调用下单工具"));

        String truncated = EvidenceFidelity.truncate(objectMapper.writeValueAsString(contract), 600);

        assertThat(truncated.length()).isLessThanOrEqualTo(600);
        assertThat(truncated).contains("\"tool\":\"getOrderDetail\"", "\"status\":\"success\"",
                "\"error\":\"\"", "\"constraints\":[\"不要重复调用下单工具\"]",
                "ERROR: 工具失败", "ORD-9001-001", "680.00", "省略");
    }

    @Test
    @DisplayName("普通长文本超预算时保留错误行和订单号并标记省略")
    void truncatesPlainTextWithProtectedLines() {
        String text = "普通说明".repeat(80) + "\n" + "填充".repeat(200)
                + "\nERROR: 查询失败\n订单号：ORD-9001-001\n" + "尾部".repeat(100);

        String truncated = EvidenceFidelity.truncate(text, 180);

        assertThat(truncated.length()).isLessThanOrEqualTo(180);
        assertThat(truncated).contains("ERROR: 查询失败", "ORD-9001-001", "省略");
    }
}
