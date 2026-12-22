# Desk Hub V1 — Personal OS 初代原型

> **Personal OS · An Open Personal AI Operating System · 让每个人拥有自己的 AI 操作系统。**
> 本仓库是 Personal OS 愿景的初代验证原型。完整愿景、理念与未来规划见 [`VISION.md`](VISION.md)（中文） / [`VISION.en.md`](VISION.en.md)（English）。

放在书桌上的克制型协调终端：感知人在不在、同步任务断点、回座时用极短语音交接，平时退后不打扰。

**仓库描述（可直接填入 GitHub 仓库 About 栏）：**

> 中文：Personal OS 初代原型：用一台旧 Android 手机做个人 AI 中枢，本地小模型理解意图、跨设备派发任务给电脑 Agent 执行并语音回传。source-available：个人免费，商用需授权。
>
> English: Personal OS — an open personal AI operating system prototype. An old Android phone acts as the ambient hub: an on-device LLM understands intent, dispatches tasks to a desktop agent, and speaks results back. Source-available: free for personal use, commercial license required.

> **许可与商用**：本项目是 source-available（源码可见）项目，**不是开源软件**。
> 个人 / 非商业使用免费；商业使用须书面授权（联系 [suzhe576@gmail.com](mailto:suzhe576@gmail.com?subject=%E3%80%90Personal%20OS%20%E5%95%86%E4%B8%9A%E6%8E%88%E6%9D%83%E5%92%A8%E8%AF%A2%E3%80%91)）。
> **授权咨询入口**：[发送邮件申请商用授权](mailto:suzhe576@gmail.com?subject=%E3%80%90Personal%20OS%20%E5%95%86%E4%B8%9A%E6%8E%88%E6%9D%83%E5%92%A8%E8%AF%A2%E3%80%91)，请说明使用主体、场景、规模与期限。个人使用与问题反馈也走同一邮箱。
> [Commercial licensing inquiry (English)](mailto:suzhe576@gmail.com?subject=Personal%20OS%20Commercial%20License%20Inquiry) — include organization, use case, scale, and duration.
> 详见根目录 [`LICENSE`](LICENSE) 与 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)。
> 本公开版本使用手机系统自带 TTS 引擎，不包含任何远程语音合成功能或第三方音色资产。

```
desk-hub-v1/
├── README.md                     ← 本文件：结构、启动、联调、验收
├── VISION.md                     ← Personal OS 愿景：理念、现状、未来与贡献者（中文）
├── VISION.en.md                  ← Personal OS vision (English)
├── LICENSE                       ← 个人免费 / 商用授权协议（source-available）
├── THIRD_PARTY_NOTICES.md        ← 第三方依赖许可声明
├── .gitignore                    ← 排除运行态/构建产物/敏感数据
├── MIUI保活与联调说明.md          ← 红米 Note 8 上的保活/权限/安装/测试步骤
├── 3D打印套筒底座参数清单.md       ← 可并行打印的外壳参数
├── android/                      ← Android 端（Kotlin + Compose + CameraX + ML Kit）
│   └── app/src/main/java/com/deskhub/
│       ├── MainActivity.kt            入口 + 权限 + 页面切换
│       ├── core/DeskHubState.kt       状态机枚举 + UI 状态流
│       ├── core/HubConfig.kt          IP/端口/防抖秒数配置
│       ├── core/PresenceAnalyzer.kt   CameraX 抽帧 + ML Kit 离线人脸检测
│       ├── core/TtsSpeaker.kt         系统 TTS 封装（手机自带引擎）
│       ├── net/PresenceClient.kt      OkHttp 上报 /presence、/handoff/ack
│       ├── net/CommandClient.kt       语音指令收件箱（/command、brief、confirm）
│       ├── service/DeskHubService.kt  前台保活服务 + 状态机 + 传感器联动
│       └── ui/DeskScreen.kt           纯黑界面 + 呼吸光带 + 配置页
└── server/                       ← PC 端最小联调服务（FastAPI）
    ├── main.py                        /presence、/command、/status、/ws 等
    ├── command_worker.py             OpenClaw 备用执行器
    ├── away_worker.py                AWAY 自动巡检 + 写博客
    ├── requirements.txt
    └── scripts/
        ├── start_server.sh            常驻监听 + 5 秒 watchdog 自动拉起
        ├── workbuddy_bridge.py        WorkBuddy 取件/brief/confirm/complete
        └── test_flow.sh               一键 curl 模拟测试
```

---

## 1. 先跑 PC 端联调服务（约 1 分钟）

要求 Python 3.10+。在电脑上执行：

```bash
cd desk-hub-v1/server
python3 -m venv .venv
source .venv/bin/activate          # Windows: .venv\Scripts\activate
pip install -r requirements.txt
python3 -m uvicorn main:app --host 0.0.0.0 --port 8787
```

看到 `Desk Hub V1 联调服务已启动` 即成功。

**查电脑局域网 IP**（手机要连同一个 Wi‑Fi）：

```bash
ipconfig getifaddr en0        # macOS Wi‑Fi
# Windows: ipconfig  → 看「IPv4 地址」
# Linux:   hostname -I
```

**自测全流程**（另开一个终端）：

```bash
bash scripts/test_flow.sh 127.0.0.1 8787
```

脚本会依次验证：健康检查 → 注入断点 → AWAY 上报（不带断点）→ 回座 RETURNED（带回断点）→ 物理静音（不带断点）→ ack 清空 → `/status`。

常用接口：

| 方法 | 路径 | 作用 |
|---|---|---|
| POST | `/presence` | 手机端状态上报；响应带回断点包 |
| POST | `/handoff/inject` | 手动注入测试断点 `{summary, pending_count}` |
| GET | `/handoff` | 查看当前断点 |
| POST | `/handoff/ack` | 确认/跳过，清空断点 |
| POST | `/command` | 语音指令入队（秒回执 auto_ack） |
| GET | `/command/pending-brief` | 启动补拉漏收的需求建议 |
| GET | `/status` | 完整调试状态 + 最近 20 条事件 |
| WS | `/ws` | 可选实时广播通道 |

手动注入一条断点：

```bash
curl -s -X POST http://电脑IP:8787/handoff/inject \
  -H 'Content-Type: application/json' \
  -d '{"summary":"你离开的 18 分钟里，接口联调已完成；邮件草稿卡在收件人确认。现在要继续吗？","pending_count":1}'
```

**电脑防火墙**：首次运行 macOS 会弹「是否允许 Python 接受传入连接」，选允许；Windows 需放行专用/公用网络的 8787 端口。

---

## 2. 编译安装 Android 端

**已编译好的 APK**：`dist/desk-hub-v1-debug.apk`（46 MB，已在本机用 JDK 17 / Gradle 8.7 / Android SDK 34 实际执行 `assembleDebug` 编译通过，零错误；可直接 `adb install -r dist/desk-hub-v1-debug.apk`）。

工程是标准 Gradle 项目（AGP 8.5.2 / Gradle 8.7 / Kotlin 1.9.24 / compileSdk 34 / minSdk 26）。

> **先下载离线语音识别模型**：仓库不附带 47 MB 的 `.onnx` 权重，编译前执行
> `bash android/scripts/download-asr-model.sh`（从 k2-fsa/sherpa-onnx 官方发布包解压所需文件）。

**方式 A（推荐）：Android Studio**
1. 安装 Android Studio（含 JDK 17）与 Android SDK Platform 34。
2. `File → Open` 选择 `desk-hub-v1/android`，等待 Gradle Sync。
3. 手机开启开发者选项 + USB 调试，连接电脑，点 Run。

**方式 B：命令行**（需本机有 JDK 17 与 Android SDK）
```bash
cd desk-hub-v1/android
gradle wrapper --gradle-version 8.7   # 首次生成 gradlew（Android Studio 打开会自动生成）
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

> 说明：仓库没有附带 `gradle-wrapper.jar`（二进制，Android Studio 导入时会自动补齐；或用已装的 Gradle 8.7 执行上面的 `gradle wrapper` 生成）。
> 可选：把本机 Android SDK 路径写入 `android/local.properties` → `sdk.dir=/Users/你的用户名/Library/Android/sdk`

---

## 3. 手机端首次配置

1. 打开 App，首次进入是配置页（也可在主界面**长按屏幕**进入）。
2. 填写：
   - **电脑局域网 IP**：第 1 步查到的 IP
   - **端口**：8787
   - **设备 ID**：默认 `rn8-desk-01`
   - **离开判定秒数**：联调建议 `30`，正式使用 `300`
3. 点「保存并启动」，首次会请求相机权限（Android 13+ 还会请求通知权限），允许后底部出现常驻通知「Desk Hub 运行中」。
4. 之后界面进入**纯黑息屏**。长按屏幕 = 配置，单击 = 确认（仅在琥珀呼吸时有效）。

**手动静音**：配置页里的开关「手动静音（等价物理遮挡）」，打开后立刻停采并上报 `muted:true`。
**物理遮挡**：盖上遮挡盖/拨动滑片触发距离传感器近距，同样进入 `MUTED_PHYSICAL`。

---

## 4. 状态机与交互契约

| 状态 | 触发 | 视觉 | 采集 / 音频 | 上报 |
|---|---|---|---|---|
| `IDLE_PRESENT` | 在座且无断点 | 全黑 | 静默待命 | `IDLE_PRESENT` |
| `AWAY_HANDOFF` | 连续无脸超阈值 | 底部柔白呼吸光带 | 允许后台接管 | `AWAY`（reason `no_face_<秒>s`） |
| `RETURN_PENDING` | 离座后再见脸 + 有断点 | 底部琥珀呼吸光带 + 极淡「轻触确认」 | 不主动出声，待点按 | `RETURNED` 取断点 |
| `MUTED_PHYSICAL` | 距离近距 / 手动静音 | 熄灭 | **停相机、停 TTS**、不上传画面 | `MUTED_PHYSICAL`，`muted:true` |

- 点按确认 → TTS 朗读 `summary` → 播完自动 `POST /handoff/ack` → 回 `IDLE_PRESENT` 全黑。
- 播报中再点按 = 跳过 → 立即停止并 ack。
- 回座但服务端无断点 → 直接回全黑 `IDLE_PRESENT`。
- 服务每 15s 发一次心跳（同一 `/presence`），断线后自然重试；网络错误不打断本地状态机。

**隐私边界**：只抽 640×480 帧做人脸有无判断，**不存图、不上传画面、不采集音频**。触发遮挡/静音后相机直接解绑。

---

## 5. 验收清单对照

| 验收项 | 怎么验 |
|---|---|
| 遮挡/移开手机前 30s 触发 AWAY，电脑收到事件 | 配置离开判定 = 30，挡住前摄离座 30s；电脑看 `/status` 或终端日志出现 `PRESENCE state:AWAY` |
| 恢复后切 RETURN_PENDING 且不自动出声 | 先 `POST /handoff/inject` 注入断点 → 挡住 30s → 移开；手机亮琥珀呼吸、不发声、电脑能看到 `RETURNED` |
| 点按确认准确朗读并回全黑 | 点屏幕 → 听到 summary 朗读 → 屏幕全黑、电脑 `latest_handoff.has_handoff=false` |
| 物理遮挡/静音后停采且后台收到 `muted:true` | 盖上镜头/打开手动静音开关；`/status` 的 `muted:true`、`device_state:MUTED_PHYSICAL` |
| 连续 2 小时无崩溃无掉线 | 看 App 通知栏常驻、电脑 `/status` 的 `last_seen` 持续更新 |

---

## 6. 联调时最容易遇到的坑

1. **电脑连不上**：手机和电脑是否同一 Wi‑Fi；路由器是否开了 AP 隔离；macOS 防火墙是否放行 Python；IP 是否变了（建议路由器给电脑固定 IP）。
2. **MIUI 后台被杀**：按 `MIUI保活与联调说明.md` 设置省电策略「无限制」+ 允许自启动。
3. **手机一直不进入 AWAY**：光线太暗或无脸阈值太高；调低「离开判定秒数」。人脸检测需要正对前摄、别被亚克力完全挡死（遮挡盖只遮镜头周围、留人脸检测视野，或遮挡即视为静音——两者二选一）。
4. **没有朗读**：MIUI 可能缺少中文 TTS 引擎，安装「讯飞语记/Google 文字转语音」或系统设置里切换 TTS 引擎；无中文时脚本会自动退回英文。
5. **服务被系统拉回重启**：前台通知需保留；不要手动划掉 App。

---

## 7. AWAY 自动任务（已接入：巡检网站 + 写 5 篇博客）

手机上报 `AWAY` 后，`hook_on_away()` 会在后台启动 `server/away_worker.py`（不阻塞 /presence 响应），依次做三件事：

1. **巡检油画官网**：统计本地页面/作品/博客/sitemap 数，并检查线上首页、sitemap、blog、定制页、作品页的 HTTP 可达性 → 写入 `away-jobs/<时间戳>/01-site-audit.md`
2. **写 5 篇新博客**：从内置选题池取 5 个尚未写过的产品线/购买/养护主题，通过本机已登录的 `openclaw agent --local`（非交互、独立 session）按站点真实事实（丙烯手绘、24×36=$260 / 36×48=$420、7–10 天、全球免邮带跟踪、PayPal）生成英文文章，套用现有博客模板写入 `blog/`，并更新 `blog/index.html` 卡片与 `sitemap.xml`
3. **打包 + 交接**：生成 `oil-gallery-blog-auto-<时间戳>.zip`（部署时覆盖上传），把 ≤3 句中文摘要 `POST /handoff/inject` 注入断点；你回座点按后手机直接朗读

相关文件与接口：
- 脚本：`server/away_worker.py`；日志/报告/文章 JSON 在 `desk-hub-v1/away-jobs/`
- `GET /jobs`：查看任务状态、最近完成摘要和日志尾部
- 冷却：两次 AWAY 触发至少间隔 90 秒（`AWAY_COOLDOWN_SEC` 可调）；选题池目前 10 个，可连续跑两轮不重复
- 依赖：本机 `openclaw` CLI 已登录可用（`openclaw agent --local --agent main ...`）；不依赖 DashScope key

注意：生成一轮约 70 秒。离开需超过阈值（默认 60s）才触发 AWAY，生成完成前若已回座，手机不会自动亮灯——请离开 **2.5 分钟以上**再回来，或回来后再离开一次触发新一轮。

---

## 8. 语音指令（手机说自然语言 → 电脑执行）

### 怎么用

1. 黑屏界面右下角有一个小**麦克风按钮**，点一下开始听（按钮变琥珀色）。
2. 直接说中英混说指令，例如：「打开 workbuddy，上传三个抖音带货视频，然后帮我给油画网站做一下 blog」「数一下博客目录有多少个文件」。
3. 说完停顿约 1.2 秒自动结束（或再点一下按钮手动结束），手机把识别出的文字发给电脑。
4. 屏幕显示「电脑执行中…」，完成后显示结果并**自动语音播报**；点一下屏幕可提前收起。

### 失败提醒（v1.3）

只要任务没有真正做成，手机会**主动提醒**，不会静默失败：

- 触发条件：连不上电脑、电脑连续 20 秒无响应、语音没听清/模型未就绪、执行超时、或电脑返回「未完成：…」（找不到文件、需要登录、缺权限等）。
- 提醒方式：**震动（短-短-长）+ 底部红色呼吸光带 + TTS 明确播报「提醒：电脑没有完成这条指令…」**。
- 失败提醒会一直留在屏幕上，直到你点按关闭；成功结果播报后 6 秒自动收起。

### 手机端

- 离线中英双语流式识别：`sherpa-onnx` + `zipformer-small-bilingual-zh-en-2023-02-16` int8 模型（约 48MB，放在 `app/src/main/assets/sherpa-onnx-streaming-zipformer-small-bilingual-zh-en/`），只在本机识别，**音频不落盘、不上传**，只把文字发给电脑。
- 关键词谐音纠正：`core/VoiceCorrections.kt` 在发送前把「沃克巴迪 / 不老格 / 欧朋克劳」等谐音还原为 `WorkBuddy / blog / openclaw`，提升自造词命中率。
- 失败提醒：`core/Feedback.kt`（震动 + 提醒播报前缀）、`ui/DeskScreen.kt`（红色呼吸条与持久提示）。
- 核心代码：`core/VoiceRecognizer.kt`（识别）、`net/CommandClient.kt`（提交/轮询）、`MainActivity.kt`（交互与 TTS 播报）。
- 需要 `RECORD_AUDIO` 权限（首次启动会和相机权限一起申请）；`VIBRATE` 为普通权限，无需弹窗。

### 电脑端

- `POST /command` `{device_id, text}` → 入队，立即返回 `{id, status: "queued"}`
- `GET /command/{id}` → `{id, status: queued|running|done|failed, result, needs_attention, blocker, ...}`（手机每 2 秒轮询）
- `GET /commands` → 最近 20 条指令
- 执行器：`server/command_worker.py` 调用本机已登录的 `openclaw agent --local`（带 shell/文件工具）执行，附带工作区、油画站点、WorkBuddy 路径等上下文；指令串行执行，避免多个 agent 同时改文件。
- 完成后结果会写入 `latest_handoff` 断点包；手机播报后自动 `POST /handoff/ack` 清空。

### 关于「打开 WorkBuddy」

WorkBuddy 桌面版本体没有可从脚本非交互调用的命令行（内置 CLI 需要登录），所以：
- 指令里的「打开 workbuddy」会由执行器用 `open -a WorkBuddy` 打开桌面 App 窗口；
- 真正执行任务（写博客、改文件、跑命令等）的是本机已登录的 `openclaw agent`，能力等价。
- 指令里提到「上传视频」时，执行器会先在 `~/Desktop`、`~/Downloads`、`~/Movies` 和工作区搜索视频文件；找不到会直接说明缺什么，不会瞎操作。

### 9. 手机端本地模型任务路由（v1.6）+ WorkBuddy 收件箱执行（v1.7）

**分工**：手机端负责接收信息、传递信息、分类信息；WorkBuddy 负责理解信息并执行。

手机识别完语音后，先调用**手机本机的千问 1.5B**（OpenAI 兼容接口，默认 `http://127.0.0.1:8080/v1/chat/completions`），由端侧模型做意图识别、分类和派发决策：

- `local`：所有提问、问人/问身份（「他是谁」「你是谁」）、问时间、确认、闲聊等 → 手机自己 TTS 回答，**不打扰电脑**。回答由本地模型用**独立助手提示词**二次生成，分类器输出的 `reply` 一律不采信；若回答复述了提示词/身份设定（如「我是手机端语音任务路由器」）或模型不可用，自动回退到内置规则回复（时间/日期/身份/致谢）。
- `cancel`：仅在原话**确实含明确取消语义**（「取消」「别做了」「停止」等）时生效 → 手机停止当前轮询并播报「已取消」。v1.5 加了硬规则校验，防止 1.5B 小模型把「他是谁」这类普通问句误判成取消。
- `computer`：写博客、改网站、上传视频、打开文件等 → 模型把口语整理成清晰指令后 `POST /command` 给电脑。
- **降级保护**：本地模型没启动、超时或输出非法 JSON 时，自动把原始识别文字直接派发电脑，不丢指令；超时默认 25 秒，可在配置页调整。
- **可观测**：语音浮层顶部显示路由标签（本地回答 / 本地回答·已纠正误判 / 派发电脑 / 降级直发 / 已取消），方便核对端侧判断是否合理。

配置页（长按黑屏进入）可改接口地址、模型名、超时秒数，或用开关关闭端侧路由。
注意：MIUI 可能杀掉后台的本地模型 App，需把它加入后台白名单/自启动，否则 127.0.0.1:8080 会连不上（此时会自动降级为直发电脑）。
代码：`core/HubConfig.kt`（配置项）、`net/LocalBrainClient.kt`（分类/派发决策）、`MainActivity.kt`（路由与降级）。

### 10. WorkBuddy 收件箱：先反推需求 → 给建议 → 确认 → 分步执行（服务端 v1.4.0 / APK v1.9）

`computer` 类指令不再交给 openclaw，而是进入电脑端「收件箱」等待 WorkBuddy 会话理解并执行。**收到指令后不直接照字面干，先做一次心智反推**：

1. **反推**：字面请求 → 背后真正要达成的目标 → 本机已有资产与证据 → 最小可行下一步。
   例：「写 10 条带货文案」→ 真实目标往往是「做/发 10 条带货视频」，文案只是中间产物；此时应先核对桌面是否已有成片，再决定是补文案、改脚本还是直接配发布包。
2. **给建议**：通过 `brief <id> --result "..."` 回填不超过 3 句中文的需求理解 + 确切建议 + 确认提示，手机立刻**轻震 + 通知栏提醒 + 语音播报**并显示在浮层，**不提前动文件或发布**。建议可带编号选项（选项一/二/三），手机说「选一 / 选二 / 选三」即可选择，「就这么办」默认第一项，「不对 / 改一下」否决。
3. **手机确认**：用户的选择经 `POST /command/{id}/confirm` 把原指令连同 `confirm_note` 重新入队；否决则直接关闭，不产生副作用。
4. **分步执行**：按确认后的方案逐步做，完成后用 `complete <id>` 回填结果；若缺关键信息或执行受阻，用 `failed --attention` 让手机震动 + 红灯 + 语音提醒。

接口：
- **常驻监听层**：`scripts/start_server.sh` 每 5 秒检查 `/health`，服务异常退出自动拉起；`~/Library/LaunchAgents/com.deskhub.server.plist` 供登录后自启（本机 launchctl 注册受限，需手动启用一次）。
- **秒回执**：`/command` 收到指令后立即写入 `auto_ack=true` 的 `brief` 回执（「已收到…等 WorkBuddy 给建议」），手机 2 秒内震动+播报，不再因会话未打开而误报「不在线」；回执期间手机继续等待，WorkBuddy 上线后用 `brief <id>` 覆盖成真实需求反推与选项，手机自动震动+通知栏+播报新建议。`auto_ack` 状态禁止手机提前确认（409）。
- `POST /command` → 收件箱入口，立即返回 `status=brief, auto_ack=true`。
- `GET /inbox` → WorkBuddy 拉取所有 `queued` 与 `auto_ack` 待反推指令。
- `POST /command/{id}/complete` → `status=done|failed|brief`；`brief` 不触发断点摘要，只向手机回填需求理解与建议。
- `POST /command/{id}/confirm` → `{confirmed: bool, note: str}`，确认后重入队或否决关闭。
- 手机端若发现指令连续 45 秒仍处于 `queued`（WorkBuddy 会话未在线），会震动 + 红灯 + 语音提醒「WorkBuddy 暂未在线，指令已暂存待办」，不无限等待。
- 快捷脚本：`workbuddy_bridge.py fetch` / `brief <id> --result "..."` / `confirm <id> --note "..."` / `dismiss <id>` / `complete <id> --status done|failed --result "..."`。
- 备用无人值守模式：启动服务时设置 `DESKHUB_EXECUTOR=openclaw` 可切回由本机 openclaw 直接执行（注意它没有抖音等平台的登录态）。

### 12. 豆包 Work CLI 分支（服务端 v1.5.1）

指令里出现「豆包 / doubao」→ 豆包；出现「workbuddy / 沃克巴迪」→ WorkBuddy 收件箱；**都没点名 → 默认执行者（现在是豆包）**。唤醒词在服务端已剔除。

```
手机语音 → POST /command
   ├─ pick_agent() = doubao    → 线程内跑 `doubao -p -`，执行完直接回填结果（不进收件箱、不等会话在线）
   └─ pick_agent() = workbuddy → 原收件箱流程不变
```

- 默认改豆包：`DESKHUB_DEFAULT_AGENT=doubao`（默认值）；想退回豆包只做显式指派、其余归 WorkBuddy，改成 `workbuddy` 后重启服务
- 显式指派永远优先：「让 workbuddy 上传三个抖音视频」仍然走 WorkBuddy，不会被默认值抢走
- 执行器：`command_worker.run_doubao()`，命令形如
  `doubao -p - -C <工作区> --permission-mode <模式>`
- 装机：`npm install -g @bytedance/doubao-cli --prefix ~/.npm-global`（本机 node 在 `/usr/local/bin/node`）
- 登录：`doubao login`（扫码，一次性），`doubao auth status --verify` 验证
- 没登录时不会静默失败，手机收到「未完成：豆包 CLI 还没登录…」

可调环境变量：

| 变量 | 默认 | 说明 |
|---|---|---|
| `DOUBAO_BIN` | `~/.npm-global/bin/doubao` | CLI 路径 |
| `DOUBAO_PERMISSION_MODE` | `ask_risky` | `ask_always` / `ask_risky` / `always_allow`；无人值守要真跑通得用 `always_allow`，风险自负 |
| `DOUBAO_MODEL` | 空 | 留空用账号默认模型，`doubao model list` 可查 |
| `DOUBAO_EFFORT` | 空 | `none`…`max` |
| `DOUBAO_TIMEOUT` | 600 | 秒 |

**已知限制**：手机端 Qwen 1.5B 分类器只有 `local / computer / cancel` 三类，且「任何带疑问语气一律 local」。所以「豆包，什么是 MoE」这类纯提问会被手机自己答掉、根本不会发到电脑。要真正把提问交给豆包，需在 `LocalBrainClient.kt` 加第 4 类 `doubao` 并重编 APK；临时绕过用命令句式：「让豆包回答：什么是 MoE」。

