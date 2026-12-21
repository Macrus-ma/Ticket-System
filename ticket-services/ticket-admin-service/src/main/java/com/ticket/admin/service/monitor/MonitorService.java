package com.ticket.admin.service.monitor;

import com.ticket.admin.dto.monitor.AlertEvent;
import com.ticket.admin.metrics.monitor.BusinessMetricHistoryStore;
import com.ticket.admin.metrics.monitor.MetricHistoryStore;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public interface MonitorService {

    Summary snapshot(boolean forceRefresh);

    void refresh();

    HistoryView history(Integer minutes, String serviceId);

    List<AlertEvent> alerts(int limit);

    BusinessView business(Integer minutes);

    /** 单个实例状态（带所属服务名，便于页面分组与告警拼接） */
    record InstanceStatus(String serviceId, String instanceId, String host, int port,
                                 String status, String detail) {
    }

    /** 单个服务状态 */
    record ServiceStatus(String serviceId, int instanceCount, int upCount, int downCount,
                                List<InstanceStatus> instances) {
    }

    /** 全量快照 */
    record Summary(int serviceCount, int instanceCount, int upCount, int downCount,
                          String generatedAt, List<ServiceStatus> services) {

        public static Summary empty() {
            return new Summary(0, 0, 0, 0, "", List.of());
        }

        /** 不可用实例清单，供告警拼接消息 */
        public List<InstanceStatus> downInstances() {
            List<InstanceStatus> down = new ArrayList<>();
            for (ServiceStatus service : services) {
                service.instances().stream().
                        filter(instance -> !"UP".equals(instance.status())).
                        forEach(down::add);
            }
            down.sort(Comparator.comparing(InstanceStatus::serviceId));
            return down;
        }
    }

    /** 单实例指标历史 */
    record InstanceHistory(String serviceId, String instanceId, List<MetricHistoryStore.MetricPoint> points) {
    }

    /** /history 响应 */
    record HistoryView(String generatedAt, int minutes, List<InstanceHistory> instances) {
    }

    /** 单实例业务指标序列 */
    record BusinessInstanceSeries(String serviceId, String instanceId,
                                         List<BusinessMetricHistoryStore.BusinessPoint> points) {
    }

    /** 单个业务指标（含各实例序列） */
    record BusinessMetricSeries(String metricName, List<BusinessInstanceSeries> instances) {
    }

    /** /business 响应 */
    record BusinessView(String generatedAt, int minutes, List<BusinessMetricSeries> metrics) {
    }
}
