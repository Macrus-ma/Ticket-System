package com.ticket.pay.service;

import com.ticket.pay.application.MockCallbackCommand;

public interface PaymentCallbackService {

    void handleMockCallback(MockCallbackCommand request);
}
