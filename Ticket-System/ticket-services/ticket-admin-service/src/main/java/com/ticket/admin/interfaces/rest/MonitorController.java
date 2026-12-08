package com.ticket.admin.interfaces.rest;

import com.ticket.admin.application.MonitorApplicationService;
import com.ticket.common.core.api.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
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
}
