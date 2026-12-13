package com.thors.module.order.controller;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.ResponseEntity;

/** Cho test ở package khác gọi các handler package-private của controller GHN. */
public final class OrderControllerAccess {
    private OrderControllerAccess() {}

    public static Object suggest(GhnController controller, int orderId) {
        return controller.suggest(orderId);
    }

    public static ResponseEntity<Object> receive(GhnWebhookController controller, String key, JsonNode body) {
        return controller.receive(key, body);
    }
}
