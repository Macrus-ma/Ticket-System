package com.ticket.pay.application;

import com.ticket.pay.application.MockCallbackCommand;

public interface PaymentCallbackService {

    void handleMockCallback(MockCallbackCommand request);
}
