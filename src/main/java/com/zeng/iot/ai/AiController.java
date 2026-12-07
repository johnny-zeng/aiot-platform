package com.zeng.iot.ai;

import com.zeng.iot.security.CurrentUser;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/ai")
public class AiController {

    private final AiSettingsService settings;
    private final ChatService chatService;
    private final AsrService asrService;

    public AiController(AiSettingsService settings, ChatService chatService, AsrService asrService) {
        this.settings = settings;
        this.chatService = chatService;
        this.asrService = asrService;
    }

    public record ChatRequest(String text) {
    }

    public record VoiceResponse(String text, ChatService.ChatResult chat) {
    }

    @GetMapping("/settings")
    public AiSettingsService.SettingsView getSettings() {
        return settings.view(CurrentUser.id());
    }

    @PutMapping("/settings")
    public AiSettingsService.SettingsView saveSettings(@RequestBody AiSettingsService.SaveRequest req) {
        return settings.save(CurrentUser.id(), req);
    }

    @PostMapping("/settings/test")
    public ChatService.TestResult test() {
        return chatService.testConnection(CurrentUser.id());
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        Long ownerId = CurrentUser.id();
        AiSettingsService.SettingsView v = settings.view(ownerId);
        boolean ready = settings.hasModel(ownerId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("modelReady", ready);
        m.put("mode", ready ? "大模型" : "手动模式");
        m.put("chatModel", v.chatModel());
        m.put("asrModel", v.asrModel());
        return m;
    }

    @PostMapping("/chat")
    public ResponseEntity<?> chat(@RequestBody ChatRequest req) {
        if (req == null || req.text() == null || req.text().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "text 不能为空"));
        }
        return ResponseEntity.ok(chatService.chat(CurrentUser.id(), req.text(), "TEXT"));
    }

    @GetMapping("/history")
    public List<ChatService.ChatLogView> history() {
        return chatService.history(CurrentUser.id());
    }

    @PostMapping(value = "/voice", consumes = org.springframework.http.MediaType.ALL_VALUE)
    public ResponseEntity<?> voice(@RequestBody(required = false) byte[] audio) {
        if (audio == null || audio.length < 1000) {
            return ResponseEntity.badRequest().body(Map.of("error", "音频太短，按住说完整一句话"));
        }
        try {
            String text = asrService.transcribe(CurrentUser.id(), audio);
            if (text == null || text.isBlank()) {
                return ResponseEntity.ok(new VoiceResponse("", new ChatService.ChatResult(
                        "没听清，再说一次？", List.of(), false)));
            }
            return ResponseEntity.ok(new VoiceResponse(text, chatService.chat(CurrentUser.id(), text, "VOICE")));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }
}
