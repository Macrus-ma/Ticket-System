package com.ticket.pay.interfaces.rest;

import com.ticket.common.core.api.Result;
import com.ticket.pay.application.MockCallbackCommand;
import com.ticket.pay.interfaces.dto.MockCallbackRequest;
import com.ticket.pay.application.PaymentCallbackService;
import jakarta.validation.Valid;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile({"local", "test"})
public class MockPaymentCallbackController {

    private final PaymentCallbackService callbacks;

    public MockPaymentCallbackController(PaymentCallbackService callbacks) {
        this.callbacks = callbacks;
    }

    @PostMapping("/pay/callback/mock")
    public Result<Void> callback(
            @Valid
            @RequestBody MockCallbackRequest request) {
        callbacks.handleMockCallback(new MockCallbackCommand(request.outOrderNo(), request.tradeNumber(), request.amount()));
        return Result.ok();
    }
}
