package com.ticket.admin.interfaces.rest;

import com.ticket.admin.application.AlertEvent;
import com.ticket.admin.application.MonitorApplicationService;
import com.ticket.common.core.api.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 监控中心接口：页面与脚本都只用这几个只读接口。
 * <p>监控中心默认只部署在内网/本机（10082），不经过网关，页面可直接访问。</p>
 */
@RestController
@RequestMapping("/admin/monitor")
public class MonitorController {

    private final MonitorApplicationService monitorApplicationService;

    public MonitorController(MonitorApplicationService monitorApplicationService) {
        this.monitorApplicationService = monitorApplicationService;
    }

    @GetMapping("/summary")
    public Result<MonitorApplicationService.Summary> summary() {
        return Result.ok(monitorApplicationService.snapshot(false));
    }

    @GetMapping("/services")
    public Result<List<MonitorApplicationService.ServiceStatus>> services() {
        return Result.ok(monitorApplicationService.snapshot(false).services());
    }

    /** 手动刷新：排查时不想等一个巡检周期 */
    @PostMapping("/refresh")
    public Result<MonitorApplicationService.Summary> refresh() {
        monitorApplicationService.refresh();
        return Result.ok(monitorApplicationService.snapshot(false));
    }

    /**
     * 实例指标历史（内存环形缓冲，重启即失）。
     *
     * @param minutes   时间窗口（分钟），默认 30，上限 1440
     * @param serviceId 可选，只查某个服务
     */
    @GetMapping("/history")
    public Result<MonitorApplicationService.HistoryView> history(
            @RequestParam(defaultValue = "30") int minutes,
            @RequestParam(required = false) String serviceId) {
        return Result.ok(monitorApplicationService.history(minutes, serviceId));
    }

    /**
     * 最近告警事件（DOWN/RECOVERY），最新在前。
     *
     * @param limit 条数上限，默认 100，最大 200
     */
    @GetMapping("/alerts")
    public Result<List<AlertEvent>> alerts(@RequestParam(defaultValue = "100") int limit) {
        return Result.ok(monitorApplicationService.alerts(limit));
    }

    /**
     * 业务指标最近点位：metricName → 每实例一组点位（内存保留，重启即失）。
     *
     * @param minutes 时间窗口（分钟），默认 30，上限 1440
     */
    @GetMapping("/business")
    public Result<MonitorApplicationService.BusinessView> business(
            @RequestParam(defaultValue = "30") int minutes) {
        return Result.ok(monitorApplicationService.business(minutes));
    }
}
