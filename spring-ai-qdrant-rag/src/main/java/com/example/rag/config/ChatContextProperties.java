package com.example.rag.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Chat 多轮上下文预算（FR-CHAT-12 / Q-07）。
 *
 * <p>V1.0 不引入 tokenizer，按字符数除以 {@code characters-per-token} 估算 token；
 * 估算只用于裁剪，不写入 usage。默认窗口 8192、提示词占用 80%，剩余留给模型输出。</p>
 */
@ConfigurationProperties(prefix = "app.chat.context")
public class ChatContextProperties {

    /** 最多纳入的历史消息条数；按完整 USER/ASSISTANT 轮裁剪，不会拆半轮。 */
    private int maxHistoryMessages = 20;
    /** 当前 Chat 模型的上下文窗口 token 数；接入 Chat Model Profile 后由 Profile 覆盖。 */
    private int contextWindowTokens = 8192;
    /** 允许提示词占用的窗口比例，剩余留给模型输出与协议开销。 */
    private double promptTokenRatio = 0.8d;
    /** 无 tokenizer 时的字符/token 估算除数。 */
    private int charactersPerToken = 4;

    /** 提示词预算（字符）。 */
    public int promptBudgetChars() {
        double budget = contextWindowTokens * promptTokenRatio * charactersPerToken;
        return Math.max(0, (int) Math.floor(budget));
    }

    public int getMaxHistoryMessages() { return maxHistoryMessages; }
    public void setMaxHistoryMessages(int maxHistoryMessages) { this.maxHistoryMessages = maxHistoryMessages; }

    public int getContextWindowTokens() { return contextWindowTokens; }
    public void setContextWindowTokens(int contextWindowTokens) { this.contextWindowTokens = contextWindowTokens; }

    public double getPromptTokenRatio() { return promptTokenRatio; }
    public void setPromptTokenRatio(double promptTokenRatio) { this.promptTokenRatio = promptTokenRatio; }

    public int getCharactersPerToken() { return charactersPerToken; }
    public void setCharactersPerToken(int charactersPerToken) { this.charactersPerToken = charactersPerToken; }
}
