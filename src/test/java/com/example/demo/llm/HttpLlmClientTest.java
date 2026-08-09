package com.example.demo.llm;

import com.example.demo.decision.Decision;
import com.example.demo.model.Order;
import com.example.demo.model.OrderType;
import org.junit.jupiter.api.Test;

import static com.example.demo.decision.Decision.DecisionType.HOLD;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真 provider 适配器（#5）的单测。放在 {@code llm} 包内以访问包级可见的 {@link HttpLlmClient}。
 * 不触网：用一个非法 baseUrl 触发同步异常，验证叙述失败时**回退到确定性理由**、绝不影响资金判断。
 */
class HttpLlmClientTest {

    @Test
    void narrationFailureFallsBackDeterministically() {
        HttpLlmClient client = new HttpLlmClient("not a url", "model-x", "dummy-key");
        Order order = new Order("O-TEST", OrderType.WITHDRAWAL, "c003", "BTC", "BTC",
                null, null, null, null, "0xCLEAN02", null, null,
                new java.math.BigDecimal("0.1"), null, "");
        Decision decision = Decision.of(HOLD, "TravelRuleRule")
                .reason("missing beneficiary info")
                .build();

        String narration = client.narrate(order, decision);

        // 回退文本必含订单号与决定理由，且不抛异常。
        assertTrue(narration.contains("O-TEST"), "应包含订单号");
        assertTrue(narration.contains("missing beneficiary info"), "应包含决定理由");
    }
}
