package com.ticket.common.web.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * 统一接口文档的服务端配置：所有引了 springdoc 的业务服务都通过 {@code com.ticket.common} 扫描到这里。
 *
 * <p>要解决的是「文档在服务端口上能看，但 Try it out 打不通」的问题：</p>
 * <ul>
 *   <li>浏览器打开的是网关的 {@code http://localhost:8080/swagger-ui.html}，spec 也由网关反代；</li>
 *   <li>服务自己的 path 是 {@code /user/auth/login} 这种带服务前缀的形式，网关要求 {@code /api} 前缀，
 *       所以第一个 server 固定成 {@code /api}（相对路径，跟随页面 origin）；</li>
 *   <li>内部接口 {@code /internal/**} 没有走网关，第二个 server 指向服务自身端口，方便直连调试。</li>
 * </ul>
 *
 * <p>securitySchemes 里声明了 bearer JWT 并作为全局要求：页面右上角 Authorize 粘贴 token 后，
 * 之后的请求会自动带 {@code Authorization} 头；不填时公共接口照常可用，受保护接口返回 401。</p>
 */
@Configuration
@ConditionalOnClass(OpenAPI.class)
public class OpenApiConfig {

    private static final String BEARER_SCHEME = "bearer-jwt";

    @Bean
    public OpenApiCustomizer ticketOpenApiCustomizer(
            @Value("${spring.application.name:ticket-service}") String applicationName,
            @Value("${server.port:8080}") String serverPort,
            @Value("${ticket.api-docs.gateway-server:/api}") String gatewayServerUrl) {
        return openApi -> {
            openApi.setInfo(new Info()
                    .title(applicationName + " 接口文档")
                    .version("1.0.0")
                    .description("""
                            - **统一网关**：`http://localhost:8080/api`，公共接口走这里（默认）。
                            - **直连服务**：`http://localhost:%s`，内部接口 `/internal/**` 没有网关路由，只能选这个。
                            - 鉴权：点右上角 Authorize，粘贴登录接口返回的 token 即可。
                            """.formatted(serverPort)));
            openApi.setServers(List.of(
                    new Server().url(gatewayServerUrl).description("统一网关（公共接口）"),
                    new Server().url("http://localhost:" + serverPort).description("直连本服务（含内部接口）")
            ));
            openApi.setComponents(withBearerScheme(openApi.getComponents()));
            openApi.addSecurityItem(new SecurityRequirement().addList(BEARER_SCHEME));
        };
    }

    /**
     * 保留 springdoc 已经生成好的 schema/components，只补一个 bearer 安全方案。
     * customizer 在 OpenAPI 构建完成后执行，直接 new Components() 会把已有模型定义冲掉。
     */
    private Components withBearerScheme(Components existing) {
        Components components = existing == null ? new Components() : existing;
        if (components.getSecuritySchemes() == null
                || !components.getSecuritySchemes().containsKey(BEARER_SCHEME)) {
            components.addSecuritySchemes(BEARER_SCHEME, new SecurityScheme()
                    .type(SecurityScheme.Type.HTTP)
                    .scheme("bearer")
                    .bearerFormat("JWT")
                    .in(SecurityScheme.In.HEADER)
                    .name("Authorization")
                    .description("网关签发的 JWT，只粘贴 token 本身，不要带 Bearer 前缀"));
        }
        return components;
    }
}
