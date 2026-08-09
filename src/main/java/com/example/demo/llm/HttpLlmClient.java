package com.example.demo.llm;

import com.example.demo.data.DataLoader;
import com.example.demo.decision.Decision;
import com.example.demo.model.Order;
import com.fasterxml.jackson.databind.JsonNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/**
 * 真 provider 叙述实现：调用 OpenAI 兼容的 {@code /chat/completions} 接口，把决定润色成一句话。
 * 保持 provider 无关（很多厂商都提供 OpenAI 兼容端点），通过环境变量配置，便于"换模型"。
 *
 * <p>三条要点：①它绝不参与决策，只做叙述；②默认永不启用（见 {@link LlmClient#fromEnvironment()}），
 * 无 key 也能离线跑；③叙述是非关键路径——任何网络 / 解析失败都回退到确定性理由，绝不影响资金判断。
 */
final class HttpLlmClient implements LlmClient {

    private final HttpClient http;
    private final String baseUrl;
    private final String model;
    private final String apiKey;

    HttpLlmClient(String baseUrl, String model, String apiKey) {
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        this.baseUrl = baseUrl;
        this.model = model;
        this.apiKey = apiKey;
    }

    /** 从环境变量装配；缺 {@code LLM_API_KEY} 直接报错（提示如何回退到 stub）。 */
    static HttpLlmClient fromEnvironment() {
        String apiKey = System.getenv("LLM_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException(
                    "LLM_API_KEY is required for the real provider. "
                            + "Unset LLM_PROVIDER (or set it to 'stub') to run offline.");
        }
        String baseUrl = envOrDefault("LLM_BASE_URL", "https://api.openai.com/v1");
        String model = envOrDefault("LLM_MODEL", "gpt-4o-mini");
        return new HttpLlmClient(baseUrl, model, apiKey);
    }

    private static String envOrDefault(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value;
    }

    @Override
    public String narrate(Order order, Decision decision) {
        try {
            String body = DataLoader.mapper().writeValueAsString(Map.of(
                    "model", model,
                    "messages", new Object[] {
                            Map.of("role", "system",
                                    "content", "你是出入金风控助手，用一句中文说明该订单的处置理由，不要新增事实。"),
                            Map.of("role", "user",
                                    "content", "订单 " + order.orderId() + "（" + order.type() + "）决定="
                                            + decision.type() + "，依据：" + decision.reason())
                    }));
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                return fallback(order, decision);
            }
            JsonNode content = DataLoader.mapper().readTree(response.body())
                    .path("choices").path(0).path("message").path("content");
            return content.isTextual() ? content.asText().strip() : fallback(order, decision);
        } catch (Exception e) {
            // 叙述失败不能影响资金判断——回退到确定性理由。
            return fallback(order, decision);
        }
    }

    private static String fallback(Order order, Decision decision) {
        return "[" + decision.type() + "] " + order.orderId()
                + " (" + order.type() + "): " + decision.reason();
    }
}
