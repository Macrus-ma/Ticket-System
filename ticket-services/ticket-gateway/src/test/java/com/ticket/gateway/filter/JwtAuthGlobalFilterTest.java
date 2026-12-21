package com.ticket.gateway.filter;

import com.ticket.common.core.constant.CommonConstants;
import com.ticket.gateway.config.BrowserOrigins;
import com.ticket.gateway.config.ClientIpResolver;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class JwtAuthGlobalFilterTest {

    private final ClientIpResolver resolver = mock(ClientIpResolver.class);
    private final JwtAuthGlobalFilter filter = new JwtAuthGlobalFilter(null, null,
            new BrowserOrigins("http://localhost:5173"), resolver);

    @Test
    void rejectsMissingSessionAndUnlistedBrowserOrigin() {
        when(resolver.resolve(any())).thenReturn("127.0.0.1");
        var privateRoute = MockServerWebExchange.from(MockServerHttpRequest.get("/api/admin/monitor/status"));
        filter.filter(privateRoute, next -> fail()).block();
        assertEquals(HttpStatus.UNAUTHORIZED, privateRoute.getResponse().getStatusCode());
        var login = MockServerWebExchange.from(MockServerHttpRequest.post(JwtAuthGlobalFilter.BROWSER_LOGIN).
                header("Origin", "http://localhost:8080"));
        filter.filter(login, next -> fail()).block();
        assertEquals(HttpStatus.FORBIDDEN, login.getResponse().getStatusCode());
    }

    @Test
    void trustedBrowserLoginForwardsOnlyGatewayIdentity() {
        when(resolver.resolve(any())).thenReturn("127.0.0.1");
        var login = MockServerWebExchange.from(MockServerHttpRequest.post(JwtAuthGlobalFilter.BROWSER_LOGIN).
                header("Origin", "http://localhost:5173").
                header(CommonConstants.HEADER_USER_ID, "12").
                header(CommonConstants.HEADER_USER_ROLE, "USER"));
        filter.filter(login, next -> {
            var headers = next.getRequest().getHeaders();
            assertNull(headers.getFirst(CommonConstants.HEADER_USER_ID));
            assertNull(headers.getFirst(CommonConstants.HEADER_USER_ROLE));
            assertEquals("127.0.0.1", headers.getFirst(CommonConstants.HEADER_CLIENT_IP));
            return Mono.empty();
        }).block();
        verify(resolver).resolve(any());
    }
}
