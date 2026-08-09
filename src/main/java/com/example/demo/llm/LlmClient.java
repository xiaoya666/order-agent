package com.example.demo.llm;

import com.example.demo.decision.Decision;
import com.example.demo.model.Order;

/**
 * 可替换的叙述后端（策略模式）。LLM 唯一的职责是把"已经做好的" {@link Decision} 变成
 * 人类可读的文字，写进审计——它绝不影响决定。这让资金路径保持确定性，也让我们能靠
 * {@link StubLlmClient} 完全离线运行。
 *
 * <p>真 provider 通过 {@code LLM_PROVIDER} 环境变量选择；未设置时默认走 stub，
 * 因此无需任何 API key 也能跑整个队列。
 */
public interface LlmClient {

    /** 为审计记录生成对该决定的人类可读解释。 */
    String narrate(Order order, Decision decision);

    /**
     * 确定性的兜底叙述：离线 stub 与真 provider 叙述失败时共用同一格式，
     * 保证任何路径下审计记录的措辞一致、可复现。
     */
    static String deterministicNarration(Order order, Decision decision) {
        return "[" + decision.type() + "] " + order.orderId()
                + " (" + order.type() + "): " + decision.reason();
    }

    /**
     * 按环境变量选择实现。默认（也是唯一的离线路径）是确定性 stub。真 provider 路径
     * 在这里按需添加，key 从环境变量读；它绝不能成为默认，以保证评测与无人值守运行
     * 都无 key、可复现。
     */
    static LlmClient fromEnvironment() {
        String provider = System.getenv("LLM_PROVIDER");
        if (provider == null || provider.isBlank() || provider.equalsIgnoreCase("stub")) {
            return new StubLlmClient();
        }
        if (provider.equalsIgnoreCase("http") || provider.equalsIgnoreCase("openai")) {
            return HttpLlmClient.fromEnvironment(); // OpenAI 兼容端点，key 走环境变量
        }
        throw new UnsupportedOperationException(
                "LLM_PROVIDER='" + provider + "' is not supported. "
                        + "Use 'stub' (default, offline) or 'http'/'openai' with LLM_API_KEY set. "
                        + "See README for details.");
    }
}

/**
 * 确定性、离线的叙述实现。可复现的输出让评测稳定，也证明整条管线零外部依赖即可工作。
 */
class StubLlmClient implements LlmClient {

    @Override
    public String narrate(Order order, Decision decision) {
        return LlmClient.deterministicNarration(order, decision);
    }
}
