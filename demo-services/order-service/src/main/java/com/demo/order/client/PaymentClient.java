package com.demo.order.client;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Imperative REST client. Note: nothing in this file names "payment-service" as a host;
 * the base URL only comes from configuration (payment-service.url).
 */
@Component
public class PaymentClient {

    private final RestClient restClient;

    public PaymentClient(@Value("${payment-service.url}") String baseUrl) {
        this.restClient = RestClient.builder().baseUrl(baseUrl).build();
    }

    public ChargeResponse charge(ChargeRequest request) {
        return restClient.post()
                .uri("/api/payments/charge")
                .body(request)
                .retrieve()
                .body(ChargeResponse.class);
    }
}
