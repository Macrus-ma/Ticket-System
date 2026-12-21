package com.ticket.pay.controller;

import com.ticket.common.core.api.Result;
import com.ticket.pay.dto.MockCallbackCommand;
import com.ticket.pay.dto.MockCallbackRequest;
import com.ticket.pay.service.PaymentCallbackService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile({"local", "test"})
@RequiredArgsConstructor
public class MockPaymentCallbackController {

    private final PaymentCallbackService paymentCallbackService;

    @PostMapping("/pay/callback/mock")
    public Result<Void> callback(
            @Valid
            @RequestBody MockCallbackRequest request) {
        paymentCallbackService.handleMockCallback(new MockCallbackCommand(request.outOrderNo(), request.tradeNumber(), request.amount()));
        return Result.ok();
    }
}
