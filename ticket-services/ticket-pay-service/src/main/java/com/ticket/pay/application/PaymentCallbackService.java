package com.ticket.pay.application;

public interface PaymentCallbackService {

    void handleMockCallback(MockCallbackCommand request);
}
