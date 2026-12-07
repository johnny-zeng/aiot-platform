package com.zeng.iot.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zeng.iot.device.DeviceService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 对话编排。工具调用循环、参数解析、结果回填全部交给 Spring AI，
 * 这里只负责三件事：挑配置、喂系统提示词、兜底纠错。
 */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    private static final String BASE_PROMPT = """
            你是「AIoT 控制平台」的设备助手，用户会用口语下达指令。
            当前账号下的设备清单：
            %s

            规则：
            1. 用户要控制设备时，必须调用工具真正执行，绝不允许只回复文字就宣称"已完成"。
            2. 用户没说设备编号时，操作清单里的第一台。
            3. 回复控制在两句话以内，说清做了什么或当前状态，不要罗列设备清单。
            4. 工具返回失败或没收到状态回报时，如实说明，不要美化。
            5. 与设备无关的闲聊，简短回答即可，不要调用工具。
            """;

    private static final String STRICT_HINT = """

            上一轮你没有调用任何工具却声称已执行。这次必须调用工具，
            用工具的返回结果来回答；如果无法执行，直接说明原因。
            """;

    private final AiSettingsService settings;
    private final ModelFactory modelFactory;
    private final DeviceService devices;
    private final ChatLogRepository logs;
    private final ObjectMapper mapper;

    public ChatService(AiSettingsService settings, ModelFactory modelFactory,
                       DeviceService devices, ChatLogRepository logs, ObjectMapper mapper) {
        this.settings = settings;
        this.modelFactory = modelFactory;
        this.devices = devices;
        this.logs = logs;
        this.mapper = mapper;
    }

    public record ChatResult(String reply, List<DeviceToolKit.Trace> toolCalls, boolean mock) {
    }

    public ChatResult chat(Long ownerId, String text, String channel) {
        if (text == null || text.isBlank()) {
            return new ChatResult("没听清，再说一次？", List.of(), false);
        }
        String input = text.trim();
        AiSettingsService.Resolved cfg = settings.resolve(ownerId);
        if (cfg == null || !cfg.usable() || !settings.hasModel(ownerId)) {
            return mockChat(ownerId, input, channel);
        }
        try {
            return realChat(ownerId, cfg, input, channel);
        } catch (Exception e) {
            log.error("调用大模型失败: {}", e.getMessage());
            String msg = "模型调用失败：" + rootMessage(e)
                    + "。可到「模型设置」检查 Base URL、API Key 和模型名。";
            saveLog(ownerId, channel, input, msg, List.of());
            return new ChatResult(msg, List.of(), false);
        }
    }

    private ChatResult realChat(Long ownerId, AiSettingsService.Resolved cfg, String input, String channel) {
        DeviceToolKit toolkit = new DeviceToolKit(ownerId, devices);
        ChatClient client = modelFactory.clientFor(ownerId, cfg);

        String reply = ask(client, toolkit, systemPrompt(ownerId), input);

        // 防线：模型声称做完了却一次工具都没调 —— 补一句强约束重试一次
        if (toolkit.traces().isEmpty() && claimsExecuted(reply)) {
            log.warn("模型声称已执行但未调用工具，重试一次。原文: {}", reply);
            DeviceToolKit retryKit = new DeviceToolKit(ownerId, devices);
            String retry = ask(client, retryKit, systemPrompt(ownerId) + STRICT_HINT, input);
            if (!retryKit.traces().isEmpty()) {
                saveLog(ownerId, channel, input, retry, retryKit.traces());
                return new ChatResult(retry, retryKit.traces(), false);
            }
            String honest = "抱歉，这次没有真正执行到设备（模型未调用工具），请再说一次。";
            saveLog(ownerId, channel, input, honest, List.of());
            return new ChatResult(honest, List.of(), false);
        }

        saveLog(ownerId, channel, input, reply, toolkit.traces());
        return new ChatResult(reply, toolkit.traces(), false);
    }

    private String ask(ChatClient client, DeviceToolKit toolkit, String system, String userText) {
        String content = client.prompt()
                .system(system)
                .user(userText)
                .tools(toolkit)
                .call()
                .content();
        return content == null || content.isBlank() ? "（模型没有返回内容）" : content.trim();
    }

    /** 带当前用户设备清单的系统提示词。给模型看真实数据，比让它猜要准得多 */
    private String systemPrompt(Long ownerId) {
        String list = devices.list(ownerId).stream()
                .map(d -> String.format("- %s（%s，%s）：%s，继电器%s",
                        d.deviceId(), d.name(),
                        d.location() == null || d.location().isBlank() ? "未填位置" : d.location(),
                        d.online() ? "在线" : "离线",
                        d.relayOn() ? "开" : "关"))
                .collect(Collectors.joining("\n"));
        return String.format(BASE_PROMPT, list.isBlank() ? "（还没有设备）" : list);
    }

    /** 试一下配置能不能用，返回模型原话和耗时 */
    public record TestResult(boolean ok, String message, long latencyMs) {
    }

    public TestResult testConnection(Long ownerId) {
        AiSettingsService.Resolved cfg = settings.resolve(ownerId);
        if (cfg == null || !cfg.usable()) {
            return new TestResult(false, "还没填完 Base URL / API Key / 模型名", 0);
        }
        long start = System.currentTimeMillis();
        try {
            ChatClient client = modelFactory.clientFor(ownerId, cfg);
            String reply = client.prompt().user("只回复两个字：正常").call().content();
            long cost = System.currentTimeMillis() - start;
            return new TestResult(true, "连接成功，模型回应：" + (reply == null ? "" : reply.trim()), cost);
        } catch (Exception e) {
            long cost = System.currentTimeMillis() - start;
            return new TestResult(false, "连接失败：" + rootMessage(e), cost);
        }
    }

    public List<ChatLogView> history(Long ownerId) {
        return logs.findTop30ByOwnerIdOrderByIdDesc(ownerId).stream()
                .map(l -> new ChatLogView(l.getId(), l.getChannel(), l.getUserText(), l.getReply(),
                        l.getToolCalls(), l.getCreatedAt()))
                .toList();
    }

    public record ChatLogView(Long id, String channel, String userText, String reply,
                              String toolCalls, java.time.Instant createdAt) {
    }

    /**
     * 没有配置模型的降级模式：关键词解析 + 直接调设备服务。
     * 目的不是"聪明"，而是保证按钮之外还有一条能讲清楚逻辑的路径。
     */
    private ChatResult mockChat(Long ownerId, String text, String channel) {
        var list = devices.list(ownerId);
        if (list.isEmpty()) {
            String msg = "当前账号还没有添加设备，先在左侧「添加设备」填一个设备编号。";
            saveLog(ownerId, channel, text, msg, List.of());
            return new ChatResult(msg, List.of(), true);
        }
        var target = list.get(0);
        String t = text.replaceAll("\\s", "");
        boolean query = t.contains("状态") || t.contains("怎么样") || t.contains("开着")
                || t.contains("在线") || t.contains("关了吗") || t.contains("开了吗");
        boolean off = t.contains("关") || t.contains("灭") || t.contains("停");
        boolean on = !off && (t.contains("开") || t.contains("亮") || t.contains("通电"));

        String reply;
        var traces = new java.util.ArrayList<DeviceToolKit.Trace>();
        if (query) {
            reply = String.format("%s（%s）%s，继电器当前为「%s」", target.deviceId(), target.name(),
                    target.online() ? "在线" : "离线", target.relayOn() ? "开" : "关");
            traces.add(new DeviceToolKit.Trace("query_state", "{}", reply));
        } else if (off || on) {
            var r = devices.setRelay(ownerId, target.deviceId(), on);
            boolean confirmed = r.published() && r.device().online()
                    && devices.awaitRelay(ownerId, target.deviceId(), on, 1000);
            reply = confirmed
                    ? String.format("%s 继电器已%s", target.deviceId(), on ? "打开" : "关闭")
                    : r.message();
            traces.add(new DeviceToolKit.Trace(on ? "turn_on" : "turn_off", "{}", reply));
        } else {
            reply = "还没有配置大模型，现在只能识别「开 / 关 / 查状态」这类指令。到右上角「模型设置」填一个 API Key 就能自然对话了。";
        }
        saveLog(ownerId, channel, text, reply, traces);
        return new ChatResult(reply, traces, true);
    }

    private void saveLog(Long ownerId, String channel, String userText, String reply,
                         List<DeviceToolKit.Trace> traces) {
        try {
            String toolsJson = traces.isEmpty() ? "[]" : mapper.writeValueAsString(traces);
            logs.save(new ChatLog(ownerId, channel == null ? "TEXT" : channel, userText, reply, toolsJson));
        } catch (Exception e) {
            log.warn("保存对话记录失败: {}", e.getMessage());
        }
    }

    private boolean claimsExecuted(String reply) {
        if (reply == null || reply.isBlank()) {
            return false;
        }
        boolean done = reply.contains("已") || reply.contains("好的") || reply.contains("完成");
        boolean action = reply.contains("开") || reply.contains("关")
                || reply.contains("启动") || reply.contains("停止");
        return done && action;
    }

    private String rootMessage(Throwable e) {
        Throwable cur = e;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        String m = cur.getMessage();
        return m == null || m.isBlank() ? cur.getClass().getSimpleName() : m;
    }
}
