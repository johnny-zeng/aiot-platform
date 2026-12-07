package com.zeng.iot.ai;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 每个用户自己的一套模型配置。一行一条，ownerId 唯一。
 * apiKey 存的是 AES-GCM 密文，读出来时只给前端掩码。
 */
@Entity
@Table(name = "ai_settings")
public class AiSettings {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private Long ownerId;

    @Column(nullable = false)
    private boolean enabled;

    @Column(length = 256)
    private String baseUrl;

    @Column(length = 512)
    private String apiKeyEncrypted;

    @Column(length = 128)
    private String chatModel;

    @Column(length = 128)
    private String asrModel;

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();

    protected AiSettings() {
    }

    public AiSettings(Long ownerId) {
        this.ownerId = ownerId;
        this.enabled = false;
        this.baseUrl = "https://dashscope.aliyuncs.com/compatible-mode";
        this.chatModel = "qwen-plus";
        this.asrModel = "qwen3-asr-flash";
    }

    public Long getId() {
        return id;
    }

    public Long getOwnerId() {
        return ownerId;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getApiKeyEncrypted() {
        return apiKeyEncrypted;
    }

    public void setApiKeyEncrypted(String apiKeyEncrypted) {
        this.apiKeyEncrypted = apiKeyEncrypted;
    }

    public String getChatModel() {
        return chatModel;
    }

    public void setChatModel(String chatModel) {
        this.chatModel = chatModel;
    }

    public String getAsrModel() {
        return asrModel;
    }

    public void setAsrModel(String asrModel) {
        this.asrModel = asrModel;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
