package com.ticket.common.web.interceptor;

import com.ticket.common.core.constant.CommonConstants;
import com.ticket.common.security.identity.ServiceIdentity;
import lombok.RequiredArgsConstructor;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnClass(RequestInterceptor.class)
@RequiredArgsConstructor
public class FeignServiceIdentityInterceptor implements RequestInterceptor {

    private final ServiceIdentity identity;

    @Override
    public void apply(RequestTemplate template) {
        if (ServiceIdentity.protects(template.path())) {
            template.header(CommonConstants.HEADER_SERVICE_TOKEN, identity.tokenFor(template.feignTarget().name()));
        }
    }
}
