# 接口文档（统一 Swagger 入口）

## 入口

服务全部启动后，浏览器打开：

```
http://localhost:8080/swagger-ui.html
```

右上角下拉框切换服务，左侧按 Tag 分组（`用户认证`、`节目服务`、`订单服务`、`内部-订单` …）。

## 这是怎么做的

```
浏览器 ──► 网关 :8080
             ├── GET /swagger-ui.html          静态页面（ticket-gateway/src/main/resources/static/）
             ├── GET /webjars/swagger-ui/**    Swagger UI 静态资源（webjar）
             └── GET /api-docs/{service}/v3/api-docs
                        └─ StripPrefix=2 ──► lb://ticket-{service}-service 的 /v3/api-docs
```

三个关键点：

1. **页面和 spec 同源**。Swagger UI 和 `/v3/api-docs` 都由 `:8080` 提供，浏览器不会跨域，
   不需要给每个服务配 CORS。
2. **不需要给网关引 springdoc**。网关是 WebFlux，`springdoc-openapi-starter-webmvc-ui` 用不了；
   离线仓库里也没有 `webflux-ui`，所以只引 `org.webjars:swagger-ui` 的静态资源，页面手写。
3. **Try it out 的服务器地址由 `springdoc` 的 `servers` 决定**。每个服务的 controller 路径是
   `/user/auth/login` 这种带服务前缀的形式，而网关要求 `/api` 前缀，所以
   `ticket-common-web` 里的 `OpenApiConfig` 统一把第一个 server 设成 `/api`（相对路径，跟随页面 origin）。

## 每个服务各自的入口（仍然保留）

```
http://localhost:8091/swagger-ui.html   user
http://localhost:8082/swagger-ui.html   base-data
http://localhost:8083/swagger-ui.html   program
http://localhost:8084/swagger-ui.html   order
http://localhost:8085/swagger-ui.html   pay
http://localhost:8086/swagger-ui.html   agent
http://localhost:8090/swagger-ui.html   customize
```

调试内部接口（`/internal/**`）时用这个，或者在上面的统一页面里把 server 切到「直连本服务」。

## 怎么用

1. 先登录拿 token：`POST /api/user/auth/login`（`captchaId/captchaCode` 走 `GET /api/user/auth/captcha`）。
2. 点右上角 **Authorize**，粘贴 token 本身（不要带 `Bearer ` 前缀），确认。
3. 之后所有请求自动带 `Authorization: Bearer <token>`；不点 Authorize 时，公共接口（节目列表、
   地区、登录注册）照常可调，受保护接口返回 401。
4. token 存在浏览器 localStorage 里，刷新页面不会丢（`persistAuthorization: true`）。

## 新增一个服务/接口

新增服务时三步：

1. **网关路由**（`ticket-services/ticket-gateway/src/main/resources/application.yml`）：
   复制一条 `api-docs-xxx`，`uri` 指向新服务、`Path=/api-docs/xxx/**`、`StripPrefix=2`。
2. **页面下拉框**（`ticket-gateway/src/main/resources/static/swagger-ui.html`）：
   在 `urls` 数组里追加一项 `{name, url: "/api-docs/xxx/v3/api-docs"}`。
3. **白名单**：`/api-docs/**` 已在 `JwtAuthGlobalFilter` 里放行，新服务不需要再改。

新增接口时，只要 controller 上有 `@Tag` / `@Operation` 就会自动出现在文档里；
没有注解也能看到路径和方法，但只有方法名，没有中文说明。

## 常见问题

| 现象 | 原因 |
|---|---|
| 页面空白、下拉框转圈 | 对应服务没启动，或没注册到 Eureka；看网关日志 `/api-docs/xxx` 是否 503 |
| 下拉框能选，但所有请求 404 | 用了旧的 `http://localhost:8083` 这种直连地址，路径缺 `/api` 前缀 |
| 内部接口（`/internal/**`）404 | 网关只路由 `/api/**`；把 server 切到「直连本服务」 |
| 全部 401 | 没点 Authorize，或 token 过期（默认 120 分钟） |
| 请求 429 | 命中网关限流规则，响应头 `Retry-After` 是等待秒数 |

## 还没做的（后续可选）

- `ticket-admin-service`（:10082，监控中心）和 `ticket-mcp-server`（:8087）没有走网关路由，
  目前不在统一页面里。要给它们加，按上面三步加路由 + 数组项即可；注意它们的 controller 前缀
  （`/admin/monitor`、`/mcp`）和网关路由要对齐。
- 没有在 CI 里导出 `openapi.json` 做接口变更 diff。要做的话在 `tools/ci/` 加一个
  `springdoc-openapi-maven-plugin` 的导出步骤，把每个服务的 `target/openapi.json` 汇总到 `docs/api/`。
