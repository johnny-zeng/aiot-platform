package com.zeng.iot.ai;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 一轮对话一条记录。既是前端的历史列表，也是"谁在什么时候让设备做了什么"的审计线索。
 */
@Entity
@Table(name = "chat_logs", indexes = @Index(name = "idx_chat_owner", columnList = "ownerId"))
public class ChatLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long ownerId;

    @Column(nullable = false, length = 16)
    private String channel;

    @Column(nullable = false, length = 1000)
    private String userText;

    @Lob
    private String reply;

    @Lob
    private String toolCalls;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    protected ChatLog() {
    }

    public ChatLog(Long ownerId, String channel, String userText, String reply, String toolCalls) {
        this.ownerId = ownerId;
        this.channel = channel;
        this.userText = userText;
        this.reply = reply;
        this.toolCalls = toolCalls;
        this.createdAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public Long getOwnerId() {
        return ownerId;
    }

    public String getChannel() {
        return channel;
    }

    public String getUserText() {
        return userText;
    }

    public String getReply() {
        return reply;
    }

    public String getToolCalls() {
        return toolCalls;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
