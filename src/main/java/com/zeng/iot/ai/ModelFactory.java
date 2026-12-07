package com.zeng.iot.ai;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按用户配置动态构建 ChatClient。
 * 之所以不用 starter 的自动装配：模型地址和 key 是每个用户在页面上填的，
 * 启动时根本没有全局 key，只能运行时按需构建。
 * 缓存键带 updatedAt，用户改了配置会自然失效，不用手动清缓存。
 */
@Service
public class ModelFactory {

    private final Map<Long, Cached> cache = new ConcurrentHashMap<>();

    private record Cached(Instant version, ChatClient client) {
    }

    public ChatClient clientFor(Long ownerId, AiSettingsService.Resolved cfg) {
        return cache.compute(ownerId, (id, old) -> {
            if (old != null && old.version().equals(cfg.version())) {
                return old;
            }
            return new Cached(cfg.version(), build(cfg));
        }).client();
    }

    private ChatClient build(AiSettingsService.Resolved cfg) {
        OpenAiApi api = OpenAiApi.builder()
                .baseUrl(cfg.baseUrl())
                .apiKey(cfg.apiKey())
                .build();

        OpenAiChatOptions options = OpenAiChatOptions.builder()
                .model(cfg.chatModel())
                .temperature(0.3)
                .build();

        OpenAiChatModel model = OpenAiChatModel.builder()
                .openAiApi(api)
                .defaultOptions(options)
                .build();

        return ChatClient.builder(model).build();
    }

    public void evict(Long ownerId) {
        cache.remove(ownerId);
    }
}
