/*
 * ============================================================================
 *  SmartSwitch · ESP8266 继电器节点  1.0.0
 * ============================================================================
 *
 *  设备自己开热点，手机浏览器配网，配对码直接显示在网页上，
 *  全程不需要串口线，也不需要按键。
 *
 *  首次上电（还没配过网）
 *    1. 设备开热点 SmartSwitch-XXXXXX（XXXXXX 是芯片 ID 后 6 位）
 *    2. 手机连这个热点，浏览器打开 http://192.168.4.1
 *    3. 页面里选家里的 WiFi、填密码、填平台地址
 *    4. 设备连上 WiFi 后自动注册，页面原地显示 6 位配对码
 *    5. 用户拿着配对码去平台网页「添加设备」→ 认领成功
 *    6. 设备关掉热点，纯 STA 跑业务
 *
 *  想换 WiFi / 换平台地址，但没有按键怎么办？
 *    连续上电断电 3 次（每次都在 5 秒内拔掉），就会重新进入配网热点。
 *    原理：正常跑起来之后往 EEPROM 写 0x5A；下次上电发现不是 0x5A，
 *    说明"上次没跑起来就被断电了"，累计 3 次就判定为用户主动触发。
 *    这也是市面上不少智能插座的做法（"开关三次进入配网"）。
 *
 *  安全设计
 *    · 设备密钥由设备自己生成，平台只存 SHA-256 摘要，平台泄露也反推不出密钥
 *    · 配对码只出现在"连着设备热点"才能打开的页面上 —— 连上热点本身就证明了物理接触
 *    · 配对码 10 分钟过期，用完即删（认领成功时删除待认领记录）
 *    · 认领成功后立刻关闭热点，端口不再对外
 *    · MQTT 用 SN 当用户名、密钥当密码，EMQX 回调平台校验摘要 + 按主题授权
 *
 *  接线（ESP-01S + 蓝色继电器板）
 *    ESP-01S 3V3   -> 继电器 VCC（5V 板给 5V 更稳，信号 3.3V 可识别）
 *    ESP-01S GND   -> 继电器 GND（必须共地）
 *    ESP-01S GPIO0 -> 继电器 IN（高电平吸合，所以 RELAY_ACTIVE_LOW=false）
 *    ESP-01S CH_PD -> 3.3V
 *
 *  注意：GPIO0 是启动脚，上电瞬间必须为高，否则进下载模式。
 *  如果继电器板把 IN 下拉到地导致开不了机，换一块带光耦隔离的板子。
 *
 *  依赖库：PubSubClient（Arduino 库管理器装）
 *          WiFi / HTTPClient / WebServer / DNSServer / EEPROM 都是 ESP8266 core 自带
 *
 *  开发板：Generic ESP8266 Module / Flash 1MB / FS:none OTA:~502KB / 115200
 * ============================================================================
 */

#include <ESP8266WiFi.h>
#include <ESP8266HTTPClient.h>
#include <ESP8266WebServer.h>
#include <DNSServer.h>
#include <PubSubClient.h>
#include <EEPROM.h>

/* ===================== 出厂默认值（配网页面可覆盖） ===================== */
// 用户第一次配网时，这个值会预填在输入框里；填过之后以 EEPROM 为准。
// 只是省去敲键盘，填错了在配网页面上直接改即可，不用重烧。
#define DEFAULT_PLATFORM  "192.168.1.100:8080"
#define DEFAULT_MQTT_PORT 1883

// 产品级密钥，必须和 application.yml 里 app.device.product-key 一致
#define PRODUCT_KEY   "esp8266-demo-product-key"

#define FIRMWARE_VER  "1.0.1"

// 配网热点的密码。留空 = 开放热点（配对码本身是第二道门，够用）
// 想更严格可以填 "12345678"，但那意味着要把密码印在机身上
#define AP_PSK        ""
/* ====================================================================== */

#define RELAY_PIN         0        // ESP-01S 可用的脚：GPIO0 / GPIO2
#define RELAY_ACTIVE_LOW  false    // 实测这块继电器板高电平吸合
#define LED_PIN           2        // 板载蓝灯，低电平点亮

/* ===================== EEPROM 布局（512 字节） ===================== */
#define EE_SIZE   512
#define A_MAGIC   0      // 1B   0xA5 = 已初始化
#define A_SECRET  1      // 32B  设备密钥（明文存本地，平台只有摘要）
#define A_SSID    33     // 33B
#define A_PSK     66     // 65B
#define A_HOST    131    // 48B  平台地址 "ip:port"
#define A_BOOT    179    // 1B   正常启动标记 0x5A
#define MAGIC_OK  0xA5
#define BOOT_DONE 0x5A
/* ================================================================== */

ESP8266WebServer server(80);
DNSServer        dnsServer;
WiFiClient       net;
PubSubClient     mqtt(net);

enum Phase { PROVISION, CONNECTING, WAIT_CLAIM, RUN, BLOCKED };

String  sn;
String  secret;
String  ssid;
String  psk;
String  platformHost = "192.168.1.100";
uint16_t platformPort = 8080;
String  pairingCode;
String  lastError;

String  scanJson = "[]";        // 缓存的 WiFi 扫描结果，避免打断 AP

Phase   phase = PROVISION;
bool    apUp = false;
bool    routesReady = false;      // Web 路由只注册一次，重复 startPortal() 时不重复注册
bool    relayOn = false;
bool    ledState = false;
bool    everConnected = false;   // 本次启动有没有连上过 WiFi（正常掉线不该拉配网热点）
bool    holdProvision = false;   // WiFi 通了但平台连不上，停在表单页让用户改地址
bool    freshConfig = false;     // 用户刚在配网页面提交的，超时判断要短一些
unsigned long apCloseAt = 0;     // 认领成功后延迟关热点，让手机能看到"✓ 已添加"

unsigned long phaseStart    = 0;
unsigned long lastPoll      = 0;
unsigned long lastRegister  = 0;
unsigned long lastBlink     = 0;
unsigned long lastReconnect = 0;
unsigned long lastWifiTry   = 0;
unsigned long bootAt        = 0;
bool          bootMarked    = false;

int  authFailures = 0;
int  lastHttpCode = 0;      // 最近一次 HTTP 状态码：<=0 表示没连上服务器

/* --------------------------------------------------------------------------
 * 前置声明
 *
 * Arduino IDE 会靠 ctags 扫一遍 .ino 自动生成函数原型，但下面 PAGE_HTML
 * 那坨 PROGMEM 字符串里有几百个括号、分号、引号，会把 ctags 的语法树搞乱，
 * 结果是"定义在这段字符串之后"的函数拿不到原型 —— 报错就是
 * "'startPortal' was not declared in this scope"。
 *
 * 手动声明一次最省事，也不用为了绕开它去调整函数顺序。
 * -------------------------------------------------------------------------- */
void startPortal();
void closePortal();
void registerRoutes();
void registerDevice();
void pollClaim();
void enterRun(const char* why);
void setRelay(bool on);
void publishState();
void blinkPattern(unsigned long onMs, unsigned long offMs);

/* ============================== 小工具 ============================== */

String chipSn() {
  char buf[24];
  sprintf(buf, "ESP8266-%06X", (unsigned) ESP.getChipId());
  return String(buf);
}

String randomSecret() {
  char buf[33];
  for (int i = 0; i < 4; i++) sprintf(buf + i * 8, "%08x", (unsigned) RANDOM_REG32);
  return String(buf);
}

void led(bool on) { digitalWrite(LED_PIN, on ? LOW : HIGH); }

void blinkPattern(unsigned long onMs, unsigned long offMs) {
  unsigned long now = millis();
  if (ledState && now - lastBlink >= onMs)      { ledState = false; lastBlink = now; led(false); }
  else if (!ledState && now - lastBlink >= offMs) { ledState = true; lastBlink = now; led(true); }
}

/* ============================== EEPROM ============================== */

void eeWriteStr(int addr, int maxLen, const String& v) {
  int n = (int) v.length();
  if (n > maxLen - 1) n = maxLen - 1;
  for (int i = 0; i < n; i++) EEPROM.write(addr + i, v[i]);
  for (int i = n; i < maxLen; i++) EEPROM.write(addr + i, 0);
}

String eeReadStr(int addr, int maxLen) {
  String s;
  s.reserve(maxLen);
  for (int i = 0; i < maxLen; i++) {
    char c = (char) EEPROM.read(addr + i);
    if (c == 0) break;
    s += c;
  }
  return s;
}

bool loadOrCreateSecret() {
  if (EEPROM.read(A_MAGIC) != MAGIC_OK) {
    secret = randomSecret();
    eeWriteStr(A_SECRET, 33, secret);
    EEPROM.write(A_MAGIC, MAGIC_OK);
    EEPROM.commit();
    Serial.println("[BOOT] 首次上电，已生成设备密钥（只存在本地，平台只有摘要）");
    return true;
  }
  secret = eeReadStr(A_SECRET, 33);
  if (secret.length() != 32) {
    secret = randomSecret();
    eeWriteStr(A_SECRET, 33, secret);
    EEPROM.commit();
    Serial.println("[BOOT] 密钥异常，已重新生成");
    return true;
  }
  return false;
}

void saveWifiConfig() {
  eeWriteStr(A_SSID, 33, ssid);
  eeWriteStr(A_PSK, 65, psk);
  eeWriteStr(A_HOST, 48, platformHost + ":" + String(platformPort));
  EEPROM.commit();
}

void loadWifiConfig() {
  ssid = eeReadStr(A_SSID, 33);
  psk  = eeReadStr(A_PSK, 65);
  String hp = eeReadStr(A_HOST, 48);
  if (hp.length() == 0) hp = DEFAULT_PLATFORM;
  int c = hp.indexOf(':');
  if (c > 0) {
    platformHost = hp.substring(0, c);
    long p = hp.substring(c + 1).toInt();
    platformPort = (p > 0 && p < 65536) ? (uint16_t) p : 8080;
  } else {
    platformHost = hp;
    platformPort = 8080;
  }
}

/* ============================== 继电器 ============================== */

void setRelay(bool on) {
  relayOn = on;
  digitalWrite(RELAY_PIN, (on ^ RELAY_ACTIVE_LOW) ? HIGH : LOW);
}

void publishState() {
  String topic = "dev/" + sn + "/state";
  String payload = relayOn ? "{\"relay\":1,\"on\":true}" : "{\"relay\":1,\"on\":false}";
  mqtt.publish(topic.c_str(), payload.c_str(), true);
}

/* ============================== HTTP ============================== */

String httpCall(const char* method, const String& path, const String& body) {
  if (WiFi.status() != WL_CONNECTED) {
    lastError = "WiFi 未连接";
    return "";
  }
  WiFiClient client;
  HTTPClient http;
  String url = "http://" + platformHost + ":" + String(platformPort) + path;
  if (!http.begin(client, url)) {
    lastError = "HTTP 初始化失败";
    return "";
  }
  http.addHeader("Content-Type", "application/json");
  http.addHeader("X-Product-Key", PRODUCT_KEY);
  http.setTimeout(6000);

  int code = (method[0] == 'P') ? http.POST(body) : http.GET();
  lastHttpCode = code;
  String resp = (code > 0) ? http.getString() : "";
  if (code <= 0) {
    lastError = "连不上平台 " + platformHost + ":" + String(platformPort);
  } else if (code == 409) {
    // 平台里有这台 SN 的记录，但密钥摘要对不上（重烧固件擦了 EEPROM 就会这样）
    lastError = "平台已有这台设备但密钥不一致，请先在平台删除它";
  } else if (code >= 400) {
    lastError = "平台返回 " + String(code);
  } else {
    lastError = "";
  }
  Serial.printf("[HTTP] %s %s -> %d\n", method, path.c_str(), code);
  http.end();
  return resp;
}

// 只取字符串字段，省得为两行 JSON 再装 ArduinoJson
String jsonStr(const String& src, const char* key) {
  String pattern = String("\"") + key + "\":\"";
  int start = src.indexOf(pattern);
  if (start < 0) return "";
  start += pattern.length();
  int end = src.indexOf('"', start);
  if (end < 0) return "";
  return src.substring(start, end);
}

/* ============================== 注册 / 认领 ============================== */

void registerDevice() {
  lastRegister = millis();
  String body = String("{\"sn\":\"") + sn +
                "\",\"secret\":\"" + secret +
                "\",\"model\":\"esp8266-relay\",\"firmware\":\"" + FIRMWARE_VER + "\"}";
  String resp = httpCall("POST", "/api/device/register", body);
  if (resp.length() == 0) {
    Serial.println("[注册] 失败：" + lastError);
    return;
  }

  String status = jsonStr(resp, "status");
  Serial.printf("[注册] 平台返回 status=%s\n", status.c_str());

  if (status == "ACTIVE") {
    enterRun("已认领过，直接连 MQTT");
  } else if (status == "DISABLED") {
    phase = BLOCKED;
    phaseStart = millis();
    Serial.println("[注册] 设备已停用");
  } else if (status == "PENDING") {
    pairingCode = jsonStr(resp, "pairingCode");
    phase = WAIT_CLAIM;
    phaseStart = millis();
    lastPoll = 0;
    freshConfig = false;          // 已经注册成功，不再是"刚填完表单"的临时状态
    // 已经配过网的老设备被删除后重新注册：WiFi 是通的，但没有热点，
    // 用户根本看不到配对码。这里补开一次配网热点，让码能显示出来。
    if (!apUp) startPortal();
    Serial.printf("[注册] 等待认领，配对码 %s\n", pairingCode.c_str());
  }
}

void pollClaim() {
  String resp = httpCall("GET", String("/api/device/status?sn=") + sn, "");
  if (resp.length() == 0) return;

  String status = jsonStr(resp, "status");
  if (status == "ACTIVE") {
    enterRun("认领成功");
  } else if (status == "DISABLED") {
    phase = BLOCKED;
    phaseStart = millis();
  } else if (status == "UNKNOWN") {
    // 平台上的待认领记录没了（过期清理 / 被删），重新注册换一个新码
    pairingCode = "";
    registerDevice();
  }
}

/* ============================== 状态切换 ============================== */

const char* phaseName() {
  switch (phase) {
    case PROVISION:  return "PROVISION";
    case CONNECTING: return "CONNECTING";
    case WAIT_CLAIM: return "WAIT_CLAIM";
    case RUN:        return "RUN";
    case BLOCKED:    return "BLOCKED";
  }
  return "UNKNOWN";
}

void closePortal() {
  if (!apUp) return;
  dnsServer.stop();
  server.stop();
  WiFi.softAPdisconnect(true);
  apUp = false;
  apCloseAt = 0;
  // 故意不切 WiFi.mode(WIFI_STA)：切 opmode 会打断正在跑的 STA 连接。
  // 只关 AP 就够了，设备会以纯 STA 的方式继续用现有的 WiFi 链路。
  Serial.println("[AP] 配网热点已关闭");
}

void enterRun(const char* why) {
  phase = RUN;
  phaseStart = millis();
  pairingCode = "";                 // 认领完就不需要再显示了
  freshConfig = false;              // 已经跑起来，不再是"刚填完表单"的临时状态
  // 不立刻关热点：手机还连着它，一断开就看不到"已添加成功"了
  if (apUp && apCloseAt == 0) {
    apCloseAt = millis() + 15000UL;
    Serial.printf("[RUN] %s，15 秒后关闭配网热点\n", why);
  } else {
    Serial.printf("[RUN] %s\n", why);
  }
  lastReconnect = 0;
}

/* ============================== 配网 Web 服务 ============================== */

const char PAGE_HTML[] PROGMEM = R"rawliteral(<!doctype html>
<html lang="zh-CN"><head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<title>SmartSwitch 配网</title>
<style>
:root{--bg:#0b1020;--card:#141b2d;--line:#243149;--txt:#e8eefc;--dim:#8b9bb8;--accent:#4d8dff;--ok:#25d07a;--warn:#ffb020}
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
body{margin:0;font:15px/1.6 -apple-system,"PingFang SC","Microsoft YaHei",sans-serif;background:radial-gradient(1200px 600px at 50% -10%,#1a2544,#0b1020 60%);color:var(--txt);min-height:100vh;display:flex;justify-content:center;padding:24px 16px}
.card{width:100%;max-width:420px;background:var(--card);border:1px solid var(--line);border-radius:20px;padding:22px;box-shadow:0 20px 60px rgba(0,0,0,.45);align-self:flex-start}
h1{font-size:19px;margin:0 0 4px}
.sub{color:var(--dim);font-size:13px;margin:0 0 16px}
label{display:block;font-size:12.5px;color:var(--dim);margin:14px 0 6px}
input,select{width:100%;padding:11px 12px;border-radius:11px;border:1px solid var(--line);background:#0e1526;color:var(--txt);font-size:15px;outline:none;font-family:inherit}
input:focus,select:focus{border-color:var(--accent)}
button{width:100%;margin-top:16px;padding:13px;border:0;border-radius:12px;background:linear-gradient(135deg,#4d8dff,#3b6fe0);color:#fff;font-size:15px;font-weight:600;cursor:pointer;font-family:inherit}
button.ghost{background:transparent;border:1px solid var(--line);color:var(--dim);font-weight:500;margin-top:8px}
.hide{display:none!important}
.code{font-size:38px;letter-spacing:10px;font-weight:700;text-align:center;padding:18px 0 18px 10px;color:#fff;background:#0e1526;border:1px dashed var(--line);border-radius:14px;margin:14px 0 8px;font-variant-numeric:tabular-nums}
.hint{color:var(--dim);font-size:13px;text-align:center;margin:8px 0 0;line-height:1.7}
.dot{display:inline-block;width:8px;height:8px;border-radius:50%;background:var(--warn);margin-right:6px;vertical-align:1px}
.dot.ok{background:var(--ok)}
.spin{width:26px;height:26px;border:3px solid #243149;border-top-color:var(--accent);border-radius:50%;animation:r .9s linear infinite;margin:26px auto}
@keyframes r{to{transform:rotate(360deg)}}
.center{text-align:center}
.sn{font-family:ui-monospace,Consolas,monospace;color:var(--dim);font-size:12.5px;text-align:center;padding-bottom:6px;border-bottom:1px solid var(--line);margin-bottom:4px}
.big{font-size:42px;text-align:center;color:var(--ok);margin:20px 0 8px}
.steps{color:var(--dim);font-size:12.5px;line-height:1.9;padding-left:18px;margin:10px 0 0}
</style></head><body>
<div class="card">
  <h1>SmartSwitch 智能开关</h1>
  <p class="sub">把设备接进你家 WiFi，三步搞定</p>
  <div class="sn" id="sn">读取设备信息…</div>

  <div id="vForm">
    <label>家里的 WiFi</label>
    <select id="ssidSel"><option value="">扫描中…</option></select>
    <label>WiFi 密码</label>
    <input id="psk" type="password" placeholder="WiFi 密码" autocomplete="off">
    <label>平台地址</label>
    <input id="host" placeholder="192.168.1.100:8080">
    <button onclick="doSave()">连接并注册</button>
    <button class="ghost" onclick="doScan()">重新扫描 WiFi</button>
    <p class="hint" id="formErr" style="color:#ff9a9a"></p>
    <p class="hint">填运行平台的那台电脑，格式 IP:端口，例如 192.168.1.100:8080（不用带 http://）</p>
  </div>

  <div id="vWait" class="hide">
    <div class="spin"></div>
    <p class="hint" id="waitMsg">正在连接 WiFi…</p>
  </div>

  <div id="vCode" class="hide">
    <p class="hint" style="margin-top:18px"><span class="dot ok"></span>已连上 WiFi，设备已注册</p>
    <div class="code" id="code">------</div>
    <p class="hint">把这个 6 位数填到平台的「添加设备」里<br>10 分钟内有效，过期会自动换新码</p>
    <button onclick="copyCode()">复制配对码</button>
    <p class="hint" id="platHint" style="margin-top:14px"></p>
  </div>

  <div id="vDone" class="hide">
    <div class="big">✓</div>
    <p class="hint">设备已添加到你的账号<br>现在可以关闭这个页面了</p>
  </div>
</div>
<script>
var $=function(i){return document.getElementById(i)};
function jget(u){return fetch(u,{cache:"no-store"}).then(function(r){return r.json()})}
function doScan(){
  $("ssidSel").innerHTML='<option value="">扫描中…</option>';
  jget("/scan?force=1").then(renderSsid).catch(function(){$("ssidSel").innerHTML='<option value="">扫描失败</option>'});
}
function renderSsid(list){
  if(!list||!list.length){$("ssidSel").innerHTML='<option value="">未发现网络</option>';return}
  var h="";
  for(var i=0;i<list.length;i++){
    var n=list[i].replace(/"/g,"&quot;");
    h+='<option value="'+n+'">'+n+'</option>';
  }
  $("ssidSel").innerHTML=h;
}
function doSave(){
  var s=$("ssidSel").value, p=$("psk").value, h=$("host").value.trim();
  if(!s){alert("先选一个 WiFi");return}
  if(!h){alert("填一下平台地址，例如 192.168.1.100:8080");return}
  fetch("/save",{method:"POST",headers:{"Content-Type":"application/x-www-form-urlencoded"},
    body:"ssid="+encodeURIComponent(s)+"&psk="+encodeURIComponent(p)+"&host="+encodeURIComponent(h)});
  show("wait");$("waitMsg").textContent="正在连接 "+s+"…";
}
function copyCode(){
  var c=$("code").textContent;
  if(navigator.clipboard&&navigator.clipboard.writeText){
    navigator.clipboard.writeText(c).then(function(){alert("已复制："+c)});
  }else{alert("配对码："+c)}
}
function show(w){
  var ids=["vForm","vWait","vCode","vDone"];
  for(var i=0;i<ids.length;i++)$(ids[i]).classList.add("hide");
  $(w).classList.remove("hide");
}
function poll(){
  jget("/status").then(function(d){
    $("sn").textContent="设备 "+d.sn;
    if(d.host&&!$("host").value)$("host").value=d.host;
    if(d.state==="RUN"){show("vDone")}
    else if(d.state==="WAIT_CLAIM"){show("vCode");$("code").textContent=d.code||"------";
      $("platHint").textContent=d.host?("平台：http://"+d.host):"";
      $("platHint").textContent+="　（要先切回家里的 WiFi 才能打开）"}
    else if(d.state==="CONNECTING"){show("vWait");$("waitMsg").textContent=d.msg||"正在连接 WiFi…"}
    else{
      show("vForm");
      $("formErr").textContent=d.msg||"";
      if($("ssidSel").dataset.loaded!=="1"){
        $("ssidSel").dataset.loaded="1";
        jget("/scan").then(renderSsid).catch(function(){});
      }
    }
  }).catch(function(){});
  setTimeout(poll,1500);
}
poll();
</script>
</body></html>)rawliteral";

void handleRoot() {
  server.send_P(200, "text/html; charset=utf-8", PAGE_HTML);
}

void handleStatus() {
  String j = "{";
  j += "\"sn\":\"" + sn + "\",";
  j += "\"state\":\"" + String(phaseName()) + "\",";
  j += "\"code\":\"" + pairingCode + "\",";
  j += "\"ssid\":\"" + ssid + "\",";
  j += "\"ip\":\"" + WiFi.localIP().toString() + "\",";
  j += "\"host\":\"" + platformHost + ":" + String(platformPort) + "\",";
  j += "\"msg\":\"" + lastError + "\"";
  j += "}";
  server.send(200, "application/json; charset=utf-8", j);
}

void handleScan() {
  // 扫描要 2 秒左右，期间 AP 会短暂中断。
  // 所以页面首次加载直接给缓存，只有用户点「重新扫描」（?force=1）才真扫。
  if (!server.hasArg("force") && scanJson.length() > 2) {
    server.send(200, "application/json; charset=utf-8", scanJson);
    return;
  }

  int n = WiFi.scanNetworks();
  String j = "[";
  for (int i = 0; i < n; i++) {
    if (i) j += ",";
    String s = WiFi.SSID(i);
    s.replace("\"", "'");
    j += "\"" + s + "\"";
  }
  j += "]";
  if (n > 0) scanJson = j;
  WiFi.scanDelete();
  server.send(200, "application/json; charset=utf-8", j);
}

void handleSave() {
  String s = server.arg("ssid");
  String p = server.arg("psk");
  String h = server.arg("host");
  s.trim(); h.trim();
  if (s.length() == 0) {
    server.send(400, "application/json", "{\"ok\":false,\"msg\":\"缺少 ssid\"}");
    return;
  }

  // 很多人会顺手把完整 URL 粘进来（http://192.168.1.100:8080/login.html），
  // 直接按冒号切会把 host 解析成 "http"，端口解析成 0，然后永远"连不上平台"。
  // 这里先把协议前缀、路径、末尾斜杠都剥掉，只留 IP:端口。
  if (h.startsWith("http://"))       h = h.substring(7);
  else if (h.startsWith("https://")) h = h.substring(8);
  int slash = h.indexOf('/');
  if (slash >= 0) h = h.substring(0, slash);
  h.trim();

  ssid = s;
  psk  = p;
  int c = h.indexOf(':');
  if (c > 0) {
    platformHost = h.substring(0, c);
    long port = h.substring(c + 1).toInt();
    platformPort = (port > 0 && port < 65536) ? (uint16_t) port : 8080;
  } else if (h.length() > 0) {
    platformHost = h;
    platformPort = 8080;
  }
  saveWifiConfig();

  // 不重启：热点保持，页面还能继续轮询到"配对码"这一步
  WiFi.begin(ssid.c_str(), psk.c_str());
  phase = CONNECTING;
  phaseStart = millis();
  pairingCode = "";
  everConnected = false;
  holdProvision = false;
  freshConfig = true;
  lastHttpCode = 0;          // 上一轮的状态码不能带过来，否则误判"平台连不上"
  lastError = "";
  Serial.printf("[配网] 提交 %s，平台 %s:%u\n", ssid.c_str(), platformHost.c_str(), (unsigned) platformPort);

  server.send(200, "application/json", "{\"ok\":true}");
}

/* ============================== MQTT ============================== */

void onMqttMessage(char* topic, byte* payload, unsigned int len) {
  String msg;
  msg.reserve(len + 1);
  for (unsigned int i = 0; i < len; i++) msg += (char) payload[i];
  Serial.printf("[cmd] %s\n", msg.c_str());

  if (msg.indexOf("\"on\":true") >= 0 || msg == "on" || msg == "1") {
    setRelay(true);
  } else if (msg.indexOf("\"on\":false") >= 0 || msg == "off" || msg == "0") {
    setRelay(false);
  } else {
    return;
  }
  publishState();
}

bool connectMqtt() {
  String cmdTopic = "dev/" + sn + "/cmd";
  String statusTopic = "dev/" + sn + "/status";

  // 遗嘱消息：设备掉线由 broker 代发 offline
  if (mqtt.connect(sn.c_str(), sn.c_str(), secret.c_str(),
                   statusTopic.c_str(), 1, true, "offline")) {
    mqtt.publish(statusTopic.c_str(), "online", true);
    mqtt.subscribe(cmdTopic.c_str(), 1);
    publishState();
    authFailures = 0;
    Serial.printf("[MQTT] 已连接 %s:%d，订阅 %s\n", platformHost.c_str(),
                  DEFAULT_MQTT_PORT, cmdTopic.c_str());
    return true;
  }

  int rc = mqtt.state();
  Serial.printf("[MQTT] 连接失败 rc=%d（4=账号密码错 5=未授权）\n", rc);

  // rc=4/5 说明平台那边的记录没了（设备被删/被停用），
  // 连续几次都这样就走一遍自注册，重新拿配对码，不用手动断电。
  if (rc == 4 || rc == 5) {
    if (++authFailures >= 3) {
      authFailures = 0;
      Serial.println("[MQTT] 连续认证失败，回到待认领重新注册");
      pairingCode = "";
      phase = WAIT_CLAIM;
      phaseStart = millis();
      registerDevice();
    }
  } else {
    authFailures = 0;
  }
  return false;
}

/* ============================== AP / 配网 ============================== */

// 路由只注册一次：ESP8266WebServer 对同一路径重复 on() 会打 warning 且不覆盖。
// startPortal() 可能被调用多次（配网失败重进、改 WiFi），所以用标志位挡住。
void registerRoutes() {
  if (routesReady) return;
  routesReady = true;

  server.on("/", HTTP_GET, handleRoot);
  server.on("/status", HTTP_GET, handleStatus);
  server.on("/scan", HTTP_GET, handleScan);
  server.on("/save", HTTP_POST, handleSave);

  // 验证型门户（captive portal）的关键一步：
  // 手机连上热点后会先请求 /generate_204、/hotspot-detect.html 之类的探测地址，
  // 把这些未知路径统统返回配网页，系统才会判定"此网络需要登录"并自动弹窗。
  // 少了这段，虽然手动输 192.168.4.1 也能开，但永远不会自动弹出。
  server.onNotFound(handleRoot);
}

void startPortal() {
  String apName = "SmartSwitch-" + sn.substring(sn.length() - 6);
  WiFi.mode(WIFI_AP_STA);
  WiFi.softAP(apName.c_str(), AP_PSK);
  dnsServer.start(53, "*", WiFi.softAPIP());   // 强制门户：连上热点自动弹页面
  registerRoutes();
  server.begin();
  apUp = true;
  Serial.println();
  Serial.println("==================================================");
  Serial.printf("  配网热点 : %s\n", apName.c_str());
  Serial.printf("  配置地址 : http://%s\n", WiFi.softAPIP().toString().c_str());
  Serial.println("==================================================");
  Serial.println();
}

/* ============================== 主流程 ============================== */

void setup() {
  Serial.begin(115200);
  delay(200);
  Serial.println("\n\n[BOOT] SmartSwitch v" FIRMWARE_VER);

  pinMode(RELAY_PIN, OUTPUT);
  digitalWrite(RELAY_PIN, RELAY_ACTIVE_LOW ? HIGH : LOW);
  pinMode(LED_PIN, OUTPUT);
  led(false);

  EEPROM.begin(EE_SIZE);
  sn = chipSn();
  Serial.printf("[BOOT] 设备编号 %s\n", sn.c_str());

  // ---- "连续断电三次进配网" 的判定 ----
  // 正常跑起来之后会写 0x5A；这里读到的不是 0x5A，说明上次没跑起来就断电了
  bool forceProvision = false;
  int bootFlag = EEPROM.read(A_BOOT);
  if (bootFlag == BOOT_DONE) {
    EEPROM.write(A_BOOT, 0);          // 先清零，等真正跑稳了再置位
    EEPROM.commit();
  } else {
    int n = bootFlag + 1;
    if (n >= 3) {
      forceProvision = true;
      n = 0;
      Serial.println("[BOOT] 检测到连续 3 次快速上电，进入配网模式");
    }
    EEPROM.write(A_BOOT, n);
    EEPROM.commit();
  }

  loadOrCreateSecret();
  loadWifiConfig();
  Serial.printf("[BOOT] 已保存 WiFi：%s，平台 %s:%u\n",
                ssid.length() ? ssid.c_str() : "(无)",
                platformHost.c_str(), (unsigned) platformPort);

  mqtt.setServer(platformHost.c_str(), DEFAULT_MQTT_PORT);
  mqtt.setCallback(onMqttMessage);
  mqtt.setBufferSize(256);
  mqtt.setKeepAlive(30);

  // 先扫一次 WiFi，缓存在 scanJson 里给配网页面用（此刻还没开 AP，不会互相打断）
  if (forceProvision || ssid.length() == 0) {
    WiFi.mode(WIFI_STA);
    WiFi.disconnect();
    delay(100);
    int n = WiFi.scanNetworks();
    String j = "[";
    for (int i = 0; i < n; i++) {
      if (i) j += ",";
      String s = WiFi.SSID(i);
      s.replace("\"", "'");
      j += "\"" + s + "\"";
    }
    j += "]";
    scanJson = j;
    WiFi.scanDelete();
    Serial.printf("[WiFi] 扫描到 %d 个网络\n", n);
  }

  bootAt = millis();
  phaseStart = millis();

  if (forceProvision || ssid.length() == 0) {
    phase = PROVISION;
    // 进配网模式不等于"配置丢了"。EEPROM 里的 WiFi 还在，这里照样在后台去连，
    // 连上之后 loop 的 PROVISION 分支会自动接回 CONNECTING。
    // 少了这一步，设备会永远停在热点模式等表单提交，看起来就像"WiFi 没保存住"。
    if (ssid.length() > 0) {
      WiFi.setAutoReconnect(true);
      WiFi.begin(ssid.c_str(), psk.c_str());
      Serial.println("[WiFi] 配网模式：后台同时尝试连接已保存的 WiFi");
    }
    startPortal();
    return;
  }

  // 已有配置：直接连
  WiFi.mode(WIFI_STA);
  WiFi.setAutoReconnect(true);
  WiFi.begin(ssid.c_str(), psk.c_str());
  phase = CONNECTING;
  Serial.print("[WiFi] 连接中");
  unsigned long t0 = millis();
  while (WiFi.status() != WL_CONNECTED && millis() - t0 < 20000) {
    delay(300);
    Serial.print(".");
  }
  Serial.println();
  if (WiFi.status() == WL_CONNECTED) {
    Serial.printf("[WiFi] 已连接，IP %s\n", WiFi.localIP().toString().c_str());
    registerDevice();
  } else {
    Serial.println("[WiFi] 连接超时，后台继续重试；连续断电 3 次可重新配网");
  }
}

void loop() {
  // ---- 配网服务（只在热点开着时跑）----
  if (apUp) {
    server.handleClient();
    dnsServer.processNextRequest();
    if (apCloseAt > 0 && millis() > apCloseAt) closePortal();
  }

  // ---- 真正跑起来了才标记"正常启动" ----
  // 关键：配网模式（PROVISION/CONNECTING）绝不能标记，否则"连续断电三次"
  // 会因为每次都算作正常启动而永远累计不到 3，那个功能就形同虚设。
  if (!bootMarked && (phase == RUN || phase == WAIT_CLAIM || phase == BLOCKED)) {
    bootMarked = true;
    EEPROM.write(A_BOOT, BOOT_DONE);
    EEPROM.commit();
    Serial.println("[BOOT] 已进入工作状态，写启动标记");
  }

  switch (phase) {

    case PROVISION:
      blinkPattern(80, 700);                 // 慢闪：等你配网
      // 用户改完路由密码之类的，设备可能在后台连上了，自动接回注册流程。
      // holdProvision 时说明"WiFi 通了但平台地址填错了"，要停在表单让人改。
      if (!holdProvision && WiFi.status() == WL_CONNECTED) {
        everConnected = true;
        phase = CONNECTING;
        phaseStart = millis();
        registerDevice();
      }
      break;

    case CONNECTING: {
      blinkPattern(150, 150);                // 中速闪：正在连 WiFi / 注册
      // 刚填完表单的人就在手机边上等，30 秒够了；
      // 冷启动的设备可能赶上路由器刚重启，给足 90 秒再判失败。
      unsigned long wifiTimeout = freshConfig ? 30000UL : 90000UL;

      if (WiFi.status() == WL_CONNECTED) {
        everConnected = true;
        if (pairingCode.length() == 0 && millis() - lastRegister > 6000) {
          registerDevice();
        }
        // WiFi 通了却一直注册不上，分两种（freshConfig = 用户刚在页面上提交过表单）：
        //  1) 刚提交完：多半是 IP / 端口填错了，退回表单，把错误写在页面上让他改
        //  2) 冷启动：平台还没起来是常态（先给板子上电、后开服务），这时不能开热点，
        //     保持中速闪一直重试，平台一起来就自己接上
        // 另外 lastHttpCode > 0 说明平台答了、只是业务错误（409 密钥冲突之类），
        // 网络没问题，继续每 6 秒重试，用户在平台上处理完就自动恢复。
        if (freshConfig && pairingCode.length() == 0
            && millis() - phaseStart > 45000 && lastHttpCode <= 0) {
          lastError = "WiFi 已连上，但连不到平台 " + platformHost + ":" + String(platformPort);
          holdProvision = true;
          phase = PROVISION;
          phaseStart = millis();
          if (!apUp) startPortal();
        }
      } else if (!everConnected && millis() - phaseStart > wifiTimeout) {
        // 从没连上过，还超时了：多半是密码错或信号太差，退回配网页让人改。
        // 已经在正常跑、只是路由器暂时掉线的设备不会走这里，免得家里凭空多个热点。
        lastError = "连接超时，检查 WiFi 密码或信号";
        holdProvision = true;
        phase = PROVISION;
        phaseStart = millis();
        if (!apUp) startPortal();
      }
      break;
    }

    case WAIT_CLAIM:
      blinkPattern(200, 1800);               // 慢闪：等认领
      if (pairingCode.length() == 0) {
        if (millis() - lastRegister > 8000) registerDevice();
      } else if (millis() - lastPoll > 3000) {
        lastPoll = millis();
        pollClaim();
      }
      break;

    case BLOCKED:
      blinkPattern(80, 80);                  // 快闪：被停用
      if (millis() - lastRegister > 60000 && WiFi.status() == WL_CONNECTED) {
        registerDevice();                    // 平台重新启用后自动恢复
      }
      break;

    case RUN: {
      if (WiFi.status() != WL_CONNECTED) {
        blinkPattern(500, 500);
        if (millis() - lastWifiTry > 10000) {
          lastWifiTry = millis();
          WiFi.begin(ssid.c_str(), psk.c_str());
        }
        break;
      }
      if (mqtt.connected()) {
        led(true);                           // 常亮：在线
        mqtt.loop();
      } else {
        blinkPattern(100, 100);
        if (millis() - lastReconnect > 3000) {
          lastReconnect = millis();
          if (WiFi.status() == WL_CONNECTED) {
            mqtt.setServer(platformHost.c_str(), DEFAULT_MQTT_PORT);
          }
          connectMqtt();
        }
      }
      break;
    }
  }
}
