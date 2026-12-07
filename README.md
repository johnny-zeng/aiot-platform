# AIoT 控制平台 · MQTT + Spring AI

![Java](https://img.shields.io/badge/Java-17-007396?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F?logo=springboot&logoColor=white)
![Spring AI](https://img.shields.io/badge/Spring%20AI-1.1-6DB33F)
![MQTT](https://img.shields.io/badge/MQTT-EMQX%206.x-660066?logo=mqtt&logoColor=white)
![License](https://img.shields.io/badge/license-MIT-blue)

**以 MQTT 为设备接入协议的 AIoT 控制平台：网页端手动控制，也可以用自然语言或语音控制；设备一机一密、配对码认领、Broker 级 ACL，多用户数据隔离，模型配置由用户自己在页面上填。**

平台本身不绑定硬件型号：任何能连 MQTT 的设备，按 `dev/{sn}/cmd` 与 `dev/{sn}/state` 的约定收发消息就能接入。仓库里的 `firmware/esp8266-relay/` 是一个 ESP8266 的参考设备端实现，包含配网、注册、认领和继电器控制。

![控制台](docs/screenshots/dashboard.png)

```
Java 17 · Spring Boot 3.5 · Spring AI 1.1 · Spring Security + JWT
MQTT (EMQX 6.x) · JPA · H2 / MySQL · 原生 HTML/CSS/JS（无构建步骤）
```

---

## 功能

| 模块 | 能力 |
|---|---|
| 账号体系 | 注册 / 登录 / JWT 鉴权，密码 BCrypt，token 7 天 |
| 设备身份 | 设备用芯片 ID 自报 SN、自生成密钥；平台只存 SHA-256 摘要 |
| 设备接入 | 设备开热点配网 → 网页显示 6 位配对码 → 用户输入认领，10 分钟有效 |
| Broker 鉴权 | EMQX HTTP 认证 + HTTP 授权：密钥不对连不上，主题越权订阅被拒 |
| 设备管理 | 增删改查、在线状态、继电器开关、重命名、停用 / 启用 |
| 多租户隔离 | 每个账号只能看到并控制自己的设备，越权返回 404 |
| 手动控制 | 网页开关，指令走 MQTT，等设备回执后才提示"已确认" |
| 自然语言控制 | Spring AI `@Tool` 工具调用：开 / 关 / 查状态 / 列设备 |
| 语音控制 | 浏览器录音 → 重采样 16k → ASR → 同一套工具链执行 |
| 模型配置 | 每个用户自己填 Base URL / API Key / 模型名，Key 用 AES-256-GCM 加密入库，接口只回掩码 |
| 降级策略 | 没配模型的用户仍可用按钮手动控制，页面明确显示"手动模式" |
| 对话记录 | 每轮对话入库，前端可翻历史，也是操作审计线索 |
| 设备离线兜底 | 90 秒无上报自动判离线，避免拔电后页面一直显示在线 |

### 界面

| 登录 | 认领设备（配网引导） |
|---|---|
| ![](docs/screenshots/login.png) | ![](docs/screenshots/pairing.png) |

## 架构

```mermaid
flowchart LR
    UI["浏览器控制台"] -- "HTTPS + Bearer" --> SEC["JWT 过滤器"]
    SEC --> DEV["DeviceService<br/>按 ownerId 隔离"]
    SEC --> AI["ChatService<br/>Spring AI ChatClient"]
    AI --> MODEL["大模型<br/>OpenAI 兼容接口"]
    AI --> TOOL["DeviceToolKit<br/>@Tool 方法"]
    TOOL --> DEV
    DEV --> DB[("H2 / MySQL<br/>users · devices<br/>device_pairings · ai_settings · chat_logs")]
    DEV -- "dev/{sn}/cmd" --> MQ["MqttClientManager<br/>账号 platform"]
    MQ -- "dev/{sn}/state" --> DEV
    MQ <--> BROKER["EMQX<br/>认证 + ACL"]
    BROKER -- "HTTP 回调" --> AUTH["/internal/mqtt/auth<br/>/internal/mqtt/acl"]
    BROKER <--> ESP["设备节点<br/>MQTT 客户端"]
    ESP -- "HTTP 自注册 / 查认领状态" --> PROV["/api/device/**"]
```

## 项目结构

```
aiot-platform/
├─ src/main/java/com/zeng/iot/
│  ├─ ai/          Spring AI 对话、@Tool 工具集、ASR、模型配置与 Key 加密
│  ├─ device/      设备实体、认领（一对配对）、CRUD、自注册接口
│  ├─ internal/    EMQX 回调：/internal/mqtt/auth 与 /acl
│  ├─ mqtt/        Paho 客户端管理、消息监听、事件分发
│  ├─ security/    JWT 签发/校验、过滤器、设备密钥摘要比对
│  ├─ user/        账号、BCrypt、登录注册
│  └─ config/      安全策略、全局异常、外部化配置
├─ src/main/resources/static/   login.html · index.html（原生 JS，无构建）
├─ firmware/esp8266-relay/       ESP8266 参考设备端固件（AP 配网 + 五状态机）
├─ docker/emqx/                  EMQX 认证与 ACL 配置
├─ docker-compose.yml            EMQX / MySQL
└─ docs/screenshots/             README 用图
```

## 设备端

接入协议与硬件无关，可替换成任何 MQTT 客户端。仓库附带一个 ESP8266（ESP-01S，1MB Flash）的参考实现：AP 配网、自注册、等待认领、MQTT 收发、继电器控制，只占用 GPIO0 一路信号线，WiFi 与平台地址都在配网页面上填写，固件里只保留 `PRODUCT_KEY` 和 `DEFAULT_PLATFORM`（预填值）。

移植到别的板子只需实现四件事：上报 `sn` 与自生成密钥、调 `/api/device/register` 取配对码、轮询 `/api/device/status` 等认领、认领后用 `sn`/密钥连 MQTT 并按 Topic 约定收发。烧录参数、状态机与常见问题见 [`firmware/README.md`](firmware/README.md)。

## 快速开始

```bash
# 1. 先起平台（EMQX 的认证要回调它，顺序不能反）
mvn -s settings.xml spring-boot:run
#    Windows 也可直接双击 run-dev.cmd

# 2. 再起 EMQX（挂了 emqx.conf，开认证 + ACL）
docker compose up -d emqx
#    管理后台 http://localhost:18083  admin / public
#    注意：如果之前手动跑过 emqx 容器，先 docker rm -f emqx，否则端口冲突

# 3. 打开 http://localhost:8080/login.html
#    注册 → 设备上电 → 手机连 SmartSwitch-XXXXXX 热点配网 → 页面显示配对码 → 输入认领
```

默认用内嵌 H2，数据落在 `./data/`，零安装。想换 MySQL：

```bash
docker compose --profile mysql up -d mysql
mvn spring-boot:run -Dspring-boot.run.profiles=mysql
```

### 配置

仓库里只有占位符，没有真实凭据。本地账号、内网地址放 `config/application-local.yml`（已被 `.gitignore` 忽略，`application.yml` 通过 `spring.config.import` 可选加载，文件不存在也不会报错）：

```yaml
# config/application-local.yml
mqtt:
  broker-url: tcp://192.168.1.100:1883   # 换成跑 EMQX 那台机器
  username: platform                     # 在 EMQX 里建的超管账号
  password: 你的密码
```

也可以用环境变量覆盖（见 `.env.example`）：`MQTT_BROKER_URL`、`MQTT_USERNAME`、`MQTT_PASSWORD`、`JWT_SECRET`、`APP_CRYPTO_KEY`、`INTERNAL_TOKEN`、`DEVICE_PRODUCT_KEY`。

`spring.profiles.active=mysql` 时连接 `application-mysql.yml` 里的 MySQL，表结构由 JPA 自动创建。

### 设备接入流程

```
设备上电（没配过网）
  ├─ 开热点 SmartSwitch-XXXXXX，手机连上打开 http://192.168.4.1
  ├─ 页面填 WiFi + 平台地址 → 连上后自动注册
  │     └─ POST /api/device/register  {sn, secret, model, firmware}
  │           └─ 平台返回 6 位配对码（10 分钟有效）
  ├─ 配网页面原地显示配对码（不需要串口、不需要按键）
  └─ 每 3 秒 GET /api/device/status?sn=...  等认领

用户网页输入 482913
  └─ POST /api/devices/claim {code}
        └─ 平台创建 devices 记录，绑定 ownerId，删掉待认领记录

设备连 MQTT
  └─ username=SN, password=设备密钥
        └─ EMQX 回调 /internal/mqtt/auth → SHA-256 比对 + status=ACTIVE 才放行
              └─ 之后所有 pub/sub 走 /internal/mqtt/acl，只能碰 dev/{自己SN}/
```

关键点：**配对码只出现在"连着设备热点"才能打开的页面上**。连上热点这件事本身
就证明了你就在设备旁边，不需要读串口或看机身标签。认领成功后 15 秒热点自动关闭。

设备没有按键，换 WiFi 或平台换 IP 时靠**连续断电 3 次**重新进入配网（原理见 `firmware/README.md`）。
误入配网模式也不用重新填 —— 固件在热点开着的同时仍会去连已保存的 WiFi，连上自动跳出。
平台暂时没起时上电，设备只会中速闪重试，不会开热点。

### Topic 约定

| Topic | 方向 | 报文 |
|---|---|---|
| `dev/{sn}/cmd` | 平台 → 设备 | `{"relay":1,"on":true}` |
| `dev/{sn}/state` | 设备 → 平台 | `{"relay":1,"on":true}`，retained |
| `dev/{sn}/status` | 设备 → 平台 | `online` / `offline`，用 LWT 遗嘱消息 |

## API

除下面标注的公开接口外，`/api/**` 都需要 `Authorization: Bearer <token>`。

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/auth/register` | 注册，返回 token |
| POST | `/api/auth/login` | 登录 |
| GET | `/api/auth/me` | 当前用户 |
| GET | `/api/devices` | 我的设备列表 |
| POST | `/api/devices/claim` | 认领设备，body `{"code":"482913"}` |
| PATCH | `/api/devices/{id}` | 改名称 / 位置 |
| POST | `/api/devices/{id}/enabled` | 停用 / 启用，body `{"enabled":false}` |
| DELETE | `/api/devices/{id}` | 删除设备 |
| POST | `/api/devices/{sn}/relay` | 下发开关，body `{"on":true}` |
| GET | `/api/ai/settings` | 读模型配置（Key 返回掩码） |
| PUT | `/api/ai/settings` | 保存模型配置 |
| POST | `/api/ai/settings/test` | 测试模型连通性 |
| POST | `/api/ai/chat` | 文字指令 |
| POST | `/api/ai/voice` | 语音指令，body 为 WAV 字节 |
| GET | `/api/ai/history` | 最近 30 条对话 |

设备侧（无 JWT，需 `X-Product-Key`）：

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/device/register` | 自注册，返回配对码 |
| GET | `/api/device/status?sn=` | 查是否已被认领（不返回配对码） |

内部接口（EMQX 回调，需 `X-Internal-Token`）：

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/internal/mqtt/auth` | 返回 `{"result":"allow"\|"deny"}` |
| POST | `/internal/mqtt/acl` | 主题级授权 |

```bash
TOKEN=$(curl -s -X POST localhost:8080/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"demo","password":"123456"}' | sed -E 's/.*"token":"([^"]+)".*/\1/')

curl -X POST localhost:8080/api/ai/chat \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"text":"把客厅的灯打开"}'
```

## 关键实现

**1. 设备身份不靠编号，靠密钥。**
SN 由芯片 ID 生成、用户改不了；设备密钥由设备自己生成，平台只存 SHA-256 摘要（32 字节随机数，用 BCrypt 会把 EMQX 每次鉴权拖死）。绑定关系由"只有拿到设备的人才能看到的配对码"证明，不是由字符串证明。

**2. 授权放在 Broker，不放在业务代码。**
多租户隔离如果只做在 HTTP 层，MQTT 层就是裸的——任何人 `mosquitto_pub` 一条就能开别人的灯。现在 EMQX 两个 HTTP 回调把所有连接卡住：认证看密钥，授权看主题前缀，`no_match = deny`，平台挂了等于全拒，不会 fail-open。实测同一个设备的密钥订阅别人的主题，SUBACK 返回 128。

**3. 模型配置按用户动态构建，不用 starter 自动装配。**
`spring-ai-starter-model-openai` 要求启动时就有全局 api-key，而这里的 key 是每个用户在页面上填的。所以只用 `spring-ai-openai` + `spring-ai-client-chat` 两个模块，运行时按 `AiSettings` 构建 `OpenAiChatModel`，按 `updatedAt` 做缓存版本号，用户改配置自动失效。

**4. 防"模型假装执行"的两道防线。**
大模型控制硬件最危险的不是调错工具，是**根本没调工具却说"已打开"**。
- 执行层：`setRelay` 发完 MQTT 会等设备回传 `state`（最多 800ms），确认后才回"已确认继电器打开"，否则如实说"没收到状态回报"；
- 对话层：`ChatService` 发现回复里含"已 / 好的 / 完成"但工具调用记录为空，会用更严格的系统提示重跑一次；仍然没调，就直接告诉用户"这次没有真正执行到设备"。

另外几处实现细节写在代码注释里：`/error` 必须放行，否则业务 404 会被安全框架二次转发成 401；不要强制 `AudioContext({sampleRate:16000})`，部分声卡会输出纯静音；EMQX 默认 `acl.conf` 最后一行是 `{allow, all}`，不删掉它 HTTP 授权源永远轮不到。

## 已知取舍

| 取舍 | 原因 |
|---|---|
| 明文 MQTT（1883） | 本地和内网够用；上公网应开 8883 + TLS。ESP-01S 只有 1MB Flash，BearSSL 握手要 30KB 连续 RAM，硬上 TLS 不值得 |
| 设备密钥当 password 直接发 | 内网可接受；公网应改成 HMAC(secret, 时间戳) 防重放，代价是设备要校时 |
| 产品密钥烧在固件里 | 作用类似阿里云 ProductKey，只挡扫端口的脚本，不是安全边界；真安全靠一机一密 |
| 语音识别没用 `AudioTranscriptionModel` | 它走 `/audio/transcriptions`，国内多数厂商（通义 qwen3-asr-flash）只提供 `/chat/completions` + `input_audio` |
| 前端没有框架 | 一个页面而已，原生 JS 省掉构建链；要长期演进再上 Vite + Vue |
| H2 默认库 + `ddl-auto: update` | 零安装演示友好；生产要换 MySQL + Flyway |

## Roadmap

- [x] 设备接入鉴权：一机一密 + 配对码认领 + EMQX ACL
- [x] AP 配网：设备开热点填 WiFi，配对码显示在网页上，不用串口不用重烧
- [x] 连续断电 3 次重新进入配网（无按键设备的通用做法）
- [ ] 设备注册码 / 扫码绑定
- [ ] 设备影子：desired / reported 分离，解决离线指令丢失
- [ ] 时序数据表 + 传感器曲线（为接 Modbus 设备铺路）
- [ ] AI 调用限流与配额（防止 key 被刷）
- [ ] 接入 Modbus RTU 网关，读 RS485 电表 / 温湿度
- [ ] 单元测试 + GitHub Actions CI
- [ ] Flyway 迁移脚本

## License

MIT
