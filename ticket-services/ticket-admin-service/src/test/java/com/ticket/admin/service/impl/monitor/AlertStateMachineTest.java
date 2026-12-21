package com.ticket.admin.service.impl.monitor;

import com.ticket.admin.dto.monitor.AlertEvent;
import com.ticket.admin.rule.monitor.AlertStateMachine;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 告警状态机单元测试。
 * <p>状态机是纯逻辑，不依赖 Spring 与网络，重点覆盖“只发一次”和“实例上下线不误报”两类边界。</p>
 */
class AlertStateMachineTest {

    /** 固定起点时间，避免测试依赖当前时钟 */
    private static final long T0 = 1_800_000_000_000L;

    private static final long MINUTE = 60_000L;

    @Test
    @DisplayName("UP 转 DOWN 只发一次，持续 DOWN 不重复发送")
    void shouldEmitDownOnlyOnce() {
        AlertStateMachine machine = new AlertStateMachine(3);

        assertThat(machine.evaluate(List.of(up("ticket-trade-service", "order-1")), T0)).isEmpty();

        List<AlertEvent> firstDown = machine.evaluate(List.of(down("ticket-trade-service", "order-1")), T0 + MINUTE);
        assertThat(firstDown).singleElement().satisfies(event -> {
            assertThat(event.type()).isEqualTo(AlertEvent.Type.DOWN);
            assertThat(event.serviceId()).isEqualTo("ticket-trade-service");
            assertThat(event.instanceId()).isEqualTo("order-1");
            assertThat(event.timestamp()).isEqualTo(T0 + MINUTE);
            assertThat(event.time()).isNotBlank();
            assertThat(event.message()).contains("状态异常").contains("DOWN");
        });

        assertThat(machine.evaluate(List.of(down("ticket-trade-service", "order-1")), T0 + 2 * MINUTE)).isEmpty();
        assertThat(machine.evaluate(List.of(down("ticket-trade-service", "order-1")), T0 + 3 * MINUTE)).isEmpty();
    }

    @Test
    @DisplayName("非 UP 转 UP 只发一次恢复，并带上异常持续时长")
    void shouldEmitRecoveryOnlyOnce() {
        AlertStateMachine machine = new AlertStateMachine(3);
        machine.evaluate(List.of(up("ticket-pay-service", "pay-1")), T0);
        assertThat(machine.evaluate(List.of(down("ticket-pay-service", "pay-1")), T0 + MINUTE)).hasSize(1);

        List<AlertEvent> recovery = machine.evaluate(List.of(up("ticket-pay-service", "pay-1")), T0 + 3 * MINUTE);
        assertThat(recovery).singleElement().satisfies(event -> {
            assertThat(event.type()).isEqualTo(AlertEvent.Type.RECOVERY);
            assertThat(event.message()).contains("已恢复").contains("2 分 0 秒");
        });

        assertThat(machine.evaluate(List.of(up("ticket-pay-service", "pay-1")), T0 + 4 * MINUTE)).isEmpty();
    }

    @Test
    @DisplayName("首次观察到的实例就是 DOWN 时也要发 DOWN（新实例上线即异常）")
    void shouldEmitDownForNewInstanceAlreadyDown() {
        AlertStateMachine machine = new AlertStateMachine(3);

        List<AlertEvent> events = machine.evaluate(List.of(down("ticket-program-service", "program-1")), T0);

        assertThat(events).singleElement().
                satisfies(event -> assertThat(event.type()).isEqualTo(AlertEvent.Type.DOWN));
    }

    @Test
    @DisplayName("新实例首次出现即为 UP 时不发事件")
    void shouldNotEmitForNewHealthyInstance() {
        AlertStateMachine machine = new AlertStateMachine(3);

        assertThat(machine.evaluate(List.of(up("ticket-stock-service", "stock-1")), T0)).isEmpty();
        assertThat(machine.evaluate(List.of(up("ticket-stock-service", "stock-1")), T0 + MINUTE)).isEmpty();
    }

    @Test
    @DisplayName("实例从注册中心消失不发恢复；连续缺席达到阈值后清理状态")
    void shouldClearStateAfterInstanceDisappearedWithoutRecovery() {
        AlertStateMachine machine = new AlertStateMachine(2);
        machine.evaluate(List.of(up("ticket-trade-service", "order-1")), T0);
        assertThat(machine.evaluate(List.of(down("ticket-trade-service", "order-1")), T0 + MINUTE)).hasSize(1);
        assertThat(machine.trackedInstanceCount()).isEqualTo(1);

        // 第 1 轮缺席：不清理，也不发事件（避免把“下线”误报成“恢复”）
        assertThat(machine.evaluate(List.of(), T0 + 2 * MINUTE)).isEmpty();
        assertThat(machine.trackedInstanceCount()).isEqualTo(1);

        // 第 2 轮缺席：达到阈值，清理状态
        assertThat(machine.evaluate(List.of(), T0 + 3 * MINUTE)).isEmpty();
        assertThat(machine.trackedInstanceCount()).isZero();

        // 状态清理后重新出现（即使是 UP）也不再补发恢复
        assertThat(machine.evaluate(List.of(up("ticket-trade-service", "order-1")), T0 + 4 * MINUTE)).isEmpty();
    }

    @Test
    @DisplayName("实例短暂消失后以原状态回来，不会重复发 DOWN")
    void shouldNotRepeatDownAfterShortDisappearance() {
        AlertStateMachine machine = new AlertStateMachine(3);
        machine.evaluate(List.of(up("ticket-trade-service", "order-1")), T0);
        assertThat(machine.evaluate(List.of(down("ticket-trade-service", "order-1")), T0 + MINUTE)).hasSize(1);

        assertThat(machine.evaluate(List.of(), T0 + 2 * MINUTE)).isEmpty();
        assertThat(machine.evaluate(List.of(down("ticket-trade-service", "order-1")), T0 + 3 * MINUTE)).isEmpty();
    }

    @Test
    @DisplayName("实例首次出现即为非 UP 之外的 UNKNOWN 状态时发 DOWN")
    void shouldTreatUnknownAsAbnormal() {
        AlertStateMachine machine = new AlertStateMachine(3);

        List<AlertEvent> events = machine.evaluate(
                List.of(new AlertStateMachine.InstanceSnapshot("ticket-ai-service", "ai-1", "UNKNOWN", "健康端点无响应")), T0);

        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.type()).isEqualTo(AlertEvent.Type.DOWN);
            assertThat(event.message()).contains("UNKNOWN").contains("健康端点无响应");
        });
    }

    @Test
    @DisplayName("多个实例各自独立判定，事件按 serviceId+instanceId 稳定排序")
    void shouldTrackInstancesIndependently() {
        AlertStateMachine machine = new AlertStateMachine(3);
        // 入参故意乱序，输出应稳定
        assertThat(machine.evaluate(List.of(
                up("ticket-pay-service", "pay-1"),
                up("ticket-trade-service", "order-1")), T0)).isEmpty();

        List<AlertEvent> events = machine.evaluate(List.of(
                down("ticket-pay-service", "pay-1"),
                down("ticket-trade-service", "order-1")), T0 + MINUTE);
        assertThat(events).extracting(AlertEvent::serviceId).
                containsExactly("ticket-pay-service", "ticket-trade-service");

        // 只有 pay 恢复：只发 pay 的 RECOVERY
        assertThat(machine.evaluate(List.of(
                up("ticket-pay-service", "pay-1"),
                down("ticket-trade-service", "order-1")), T0 + 2 * MINUTE)).
                singleElement().
                satisfies(event -> {
                    assertThat(event.type()).isEqualTo(AlertEvent.Type.RECOVERY);
                    assertThat(event.serviceId()).isEqualTo("ticket-pay-service");
                });
    }

    @Test
    @DisplayName("非 UP 之间互相切换（DOWN→UNKNOWN）不算恢复，不发事件")
    void shouldNotEmitBetweenNonUpStatuses() {
        AlertStateMachine machine = new AlertStateMachine(3);
        machine.evaluate(List.of(up("ticket-trade-service", "order-1")), T0);
        assertThat(machine.evaluate(List.of(down("ticket-trade-service", "order-1")), T0 + MINUTE)).hasSize(1);

        assertThat(machine.evaluate(List.of(status("ticket-trade-service", "order-1", "UNKNOWN", "")), T0 + 2 * MINUTE)).
                isEmpty();
    }

    @Test
    @DisplayName("缺席容忍轮数小于 1 时按 1 处理")
    void shouldTreatNonPositiveAbsenceToleranceAsOne() {
        AlertStateMachine machine = new AlertStateMachine(0);
        machine.evaluate(List.of(up("ticket-trade-service", "order-1")), T0);
        assertThat(machine.evaluate(List.of(), T0 + MINUTE)).isEmpty();
        assertThat(machine.trackedInstanceCount()).isZero();
    }

    private AlertStateMachine.InstanceSnapshot up(String serviceId, String instanceId) {
        return status(serviceId, instanceId, "UP", "");
    }

    private AlertStateMachine.InstanceSnapshot down(String serviceId, String instanceId) {
        return status(serviceId, instanceId, "DOWN", "actuator 不可达");
    }

    private AlertStateMachine.InstanceSnapshot status(String serviceId, String instanceId, String status, String detail) {
        return new AlertStateMachine.InstanceSnapshot(serviceId, instanceId, status, detail);
    }
}
