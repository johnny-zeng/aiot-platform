package com.zeng.iot.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 语音识别。这里没有用 Spring AI 的 AudioTranscriptionModel，
 * 因为它走的是 OpenAI 的 /audio/transcriptions，而通义 qwen3-asr-flash
 * 和国内多数厂商只提供 /chat/completions + input_audio 形式，
 * 用 Spring AI 反而要绕。所以单独留一个 60 行的小服务，接口层隔离好。
 */
@Service
public class AsrService {

    private static final Logger log = LoggerFactory.getLogger(AsrService.class);

    private final AiSettingsService settings;
    private final ObjectMapper mapper;
    private final RestClient http = RestClient.builder().build();

    public AsrService(AiSettingsService settings, ObjectMapper mapper) {
        this.settings = settings;
        this.mapper = mapper;
    }

    public String transcribe(Long ownerId, byte[] wav) {
        AiSettingsService.Resolved cfg = settings.resolve(ownerId);
        if (cfg == null || !cfg.usable()) {
            throw new IllegalStateException("没有配置模型，语音识别不可用");
        }
        if (cfg.asrModel() == null || cfg.asrModel().isBlank()) {
            throw new IllegalStateException("没有配置语音识别模型名，例如 qwen3-asr-flash");
        }
        logWav(wav);

        String dataUrl = "data:audio/wav;base64," + Base64.getEncoder().encodeToString(wav);
        Map<String, Object> audioPart = new LinkedHashMap<>();
        audioPart.put("type", "input_audio");
        audioPart.put("input_audio", Map.of("data", dataUrl));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", cfg.asrModel());
        body.put("messages", List.of(Map.of("role", "user", "content", List.of(audioPart))));
        body.put("stream", false);
        body.put("asr_options", Map.of("enable_itn", true));

        String url = cfg.baseUrl() + "/v1/chat/completions";
        try {
            String raw = http.post()
                    .uri(url)
                    .header("Authorization", "Bearer " + cfg.apiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
            String text = extractText(mapper.readTree(raw));
            log.info("ASR 结果: {}", text);
            return text;
        } catch (Exception e) {
            log.warn("语音识别失败: {}", e.getMessage());
            throw new IllegalStateException("语音识别失败：" + e.getMessage());
        }
    }

    private String extractText(JsonNode resp) {
        JsonNode content = resp.at("/choices/0/message/content");
        if (content.isTextual()) {
            return content.asText().trim();
        }
        if (content.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonNode part : content) {
                if (part.hasNonNull("text")) {
                    sb.append(part.get("text").asText());
                }
            }
            return sb.toString().trim();
        }
        return "";
    }

    /** 识别不准时先看这一行：采样率、时长、峰值对不对 */
    private void logWav(byte[] wav) {
        try {
            ByteBuffer b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
            int channels = Short.toUnsignedInt(b.getShort(22));
            int rate = b.getInt(24);
            int bits = Short.toUnsignedInt(b.getShort(34));
            int frameBytes = Math.max(1, channels * Math.max(bits, 8) / 8);
            double secs = (wav.length - 44) / (double) (rate * frameBytes);
            int peak = 0;
            for (int i = 44; i + 1 < wav.length; i += 2) {
                int a = Math.abs((int) b.getShort(i));
                if (a > peak) {
                    peak = a;
                }
            }
            log.info("收到音频 {} 字节 | {} Hz / {} 声道 / {} bit | {}s | 峰值 {}/32767",
                    wav.length, rate, channels, bits, String.format("%.1f", secs), peak);
        } catch (Exception e) {
            log.warn("WAV 头解析失败: {}", e.getMessage());
        }
    }
}
