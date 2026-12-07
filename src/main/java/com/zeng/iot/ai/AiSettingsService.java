package com.zeng.iot.ai;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Service
public class AiSettingsService {

    private final AiSettingsRepository repository;
    private final CryptoService crypto;

    public AiSettingsService(AiSettingsRepository repository, CryptoService crypto) {
        this.repository = repository;
        this.crypto = crypto;
    }

    /** 给前端的视图，绝不返回明文 key */
    public record SettingsView(boolean enabled, boolean configured, String baseUrl,
                               String apiKeyMasked, String chatModel, String asrModel,
                               Instant updatedAt) {
    }

    public record SaveRequest(Boolean enabled, String baseUrl, String apiKey,
                              String chatModel, String asrModel) {
    }

    /** 内部使用的完整配置（含明文 key），只在本机内存里流转 */
    public record Resolved(String baseUrl, String apiKey, String chatModel, String asrModel,
                           Instant version) {
        public boolean usable() {
            return apiKey != null && !apiKey.isBlank()
                    && baseUrl != null && !baseUrl.isBlank()
                    && chatModel != null && !chatModel.isBlank();
        }
    }

    @Transactional
    public SettingsView save(Long ownerId, SaveRequest req) {
        AiSettings s = repository.findByOwnerId(ownerId).orElseGet(() -> new AiSettings(ownerId));
        if (req.enabled() != null) {
            s.setEnabled(req.enabled());
        }
        if (req.baseUrl() != null) {
            s.setBaseUrl(normalizeBaseUrl(req.baseUrl()));
        }
        // 前端回传掩码时表示"不修改 key"，只有真正的新 key 才覆盖
        String key = req.apiKey();
        if (key != null && !key.isBlank() && !key.contains("****")) {
            s.setApiKeyEncrypted(crypto.encrypt(key.trim()));
        }
        if (req.chatModel() != null && !req.chatModel().isBlank()) {
            s.setChatModel(req.chatModel().trim());
        }
        if (req.asrModel() != null && !req.asrModel().isBlank()) {
            s.setAsrModel(req.asrModel().trim());
        }
        s.setUpdatedAt(Instant.now());
        return view(repository.save(s));
    }

    @Transactional(readOnly = true)
    public SettingsView view(Long ownerId) {
        return repository.findByOwnerId(ownerId)
                .map(this::view)
                .orElseGet(() -> new SettingsView(false, false,
                        "https://dashscope.aliyuncs.com/compatible-mode", null,
                        "qwen-plus", "qwen3-asr-flash", null));
    }

    @Transactional(readOnly = true)
    public Resolved resolve(Long ownerId) {
        return repository.findByOwnerId(ownerId).map(s -> {
            String key;
            try {
                key = crypto.decrypt(s.getApiKeyEncrypted());
            } catch (Exception e) {
                key = null;
            }
            return new Resolved(s.getBaseUrl(), key, s.getChatModel(), s.getAsrModel(), s.getUpdatedAt());
        }).orElse(null);
    }

    /** 用户在页面上开了开关且填了 key，才算"可以使用大模型" */
    public boolean hasModel(Long ownerId) {
        return repository.findByOwnerId(ownerId)
                .map(s -> s.isEnabled() && s.getApiKeyEncrypted() != null && !s.getApiKeyEncrypted().isBlank())
                .orElse(false);
    }

    private SettingsView view(AiSettings s) {
        boolean hasKey = s.getApiKeyEncrypted() != null && !s.getApiKeyEncrypted().isBlank();
        return new SettingsView(s.isEnabled(), hasKey, s.getBaseUrl(), mask(hasKey), s.getChatModel(),
                s.getAsrModel(), s.getUpdatedAt());
    }

    private String mask(boolean hasKey) {
        return hasKey ? "sk-****（已保存，留空表示不修改）" : null;
    }

    /** 允许用户粘 https://api.deepseek.com/v1 这种，统一去掉结尾的 / 和 /v1 */
    private String normalizeBaseUrl(String raw) {
        String url = raw.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        if (url.endsWith("/v1")) {
            url = url.substring(0, url.length() - 3);
        }
        return url;
    }
}
