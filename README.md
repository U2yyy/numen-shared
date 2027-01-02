<div align="center">

<img src="fabric-common/src/main/resources/assets/numen_shared/icon.png" alt="Numen Shared" width="128">

# Numen Shared

[English](README_EN.md) · **简体中文** · 1.0.0-beta.3 · Fabric / Forge 1.20.1 · Fabric / NeoForge 1.21.1 · Numen 0.1.8-beta · MIT

</div>

**房主按 `R`，在伴侣资料页把「共享模式」切到「全队文字」或「全队共享（含 3D 语音）」，好友就能在公屏和她说话。** 单人世界和开放局域网默认使用 [Numen（言出法随）](https://github.com/Dwinovo/minecraft-numen) 原生伴侣。无客户端的独立服务端自动使用[无头模式](#独立服务端无头模式)。

## 局域网上手

1. 房主安装 Numen Shared。好友想用语音也装同版扩展，只用公屏文字可以不装。双方的基础依赖见[安装](#安装)。
2. 房主按 `R` 选中自己的伴侣，在「设置 → 语音」开启语音并绑定声线，在「设置 → 语音输入」配置服务商和 Key。进入伴侣资料页选择共享模式，查看进服自检或执行 `/numen shared status`。
3. 房主继续用 Numen 原生 `R / Y / V`。好友按住 `B` 说话，松开后提交识别，单次最长 15 秒。按键可在游戏控制设置里改绑。录音时实时显示 HUD 胶囊，识别结束后在聊天栏回显最终字幕。伴侣的回复会显示聊天行和头顶气泡，附近玩家还能听到跟随实体的 3D 语音。

| 共享模式 | 效果 |
| --- | --- |
| 关闭（默认） | 停止共享、清队，保留原生伴侣 |
| 全队文字 | 接收公屏聊天，回复转发给队友。房主的原生朗读照常工作 |
| 全队共享（含 3D 语音） | 增加按键录音和共享朗读。未装扩展的好友自动使用公屏文字 |

房主原有的模型、密钥、皮肤、人设、思考流和语音配置继续生效。局域网无需额外配置文件或虚拟主人，不生成 `config/numen_shared/`。共享模式由 Numen 随名册保存。房主只能共享自己本机接入大脑的伴侣，无法读取好友本机的钥匙串或大脑。

- **点名和喊停**。公屏可输入 `@Aria 跟我来`，或直接写完整名字，忽略大小写。点名多只会分别回应。没点名时选同维度最近的一只，均跨维度则选列表第一只。语音只选语音档伴侣，识别期间关闭共享或替换座席会使原目标失效。说「闭嘴」「停一下」「别说了」或 `stop`、`shut up` 可立即打断目标并清空朗读。
- **顺序播放**。扩展只接管房主语音档伴侣的朗读，不写 Numen 的 `ui.json`。每句合成一次，房主直接播放本机 24 kHz 单声道 PCM，好友通过游戏连接接收 IMA-ADPCM。每只伴侣按句序播放，句间隔 250 ms，工具回合追加到队尾。合成和播放队列各限 8 句，拥塞或合成超时会舍弃语音，文字仍保留。
- **收听范围**。默认同维度 48 格，音量受游戏「语音」滑块控制。队友受伤提醒距离为 32 格，排除友伤，房主遇险由 Numen 处理。
- **分享范围**。「全队」包括世界内所有真人玩家。原生面板触发的文字回复也会转发。公屏、按键录音、转写和游戏状态可能发送到房主配置的服务。请先告知队友，私人对话前关闭共享。

## 安装

1. 双方安装对应加载器和 Numen `0.1.8-beta`：
   - **Fabric 1.20.1 / 1.21.1**：Fabric Loader `>=0.18.1` + 对应版本 Fabric API；
   - **Forge 1.20.1**：Forge `>=47`（Java 17）；
   - **NeoForge 1.21.1**：NeoForge `>=21.1`（Java 21）。
   Minecraft 1.20.1 使用 Java 17，1.21.1 使用 Java 21。
2. 把对应版本的 Numen Shared jar 放入房主或独立服的 `mods/` 并重启。要使用语音的好友也安装扩展，无需填写 Key。
3. 语音复用 Minecraft 原版 TCP 连接，无需额外语音模组或 UDP 隧道。FRP 只需转发当前游戏的 TCP 端口。协议不匹配时回到公屏文字。

### 整合包兼容

Homestead 1.20.1 请使用 Fabric 1.20.1 版；Forge 1.20.1 整合包请使用 Forge 1.20.1 版；NeoForge 1.21.1 请使用 NeoForge 1.21.1 版。为避开 Xaero 小地图初始化期间的崩溃，独立服务端的首次自动召唤推迟到服务器第一个 tick。与 Sound Physics Remastered 同用时，若近处能听见、隔墙听不清，先在同维度无遮挡处对比，再检查客户端的声音遮挡设置。

## 独立服务端无头模式

Dedicated Server 自动启用独立大脑，虚拟主人由 `NumenBrainBridge` 管理。服务端保管密钥，玩家下线后服务器可继续运行。默认伴侣是 Aria。

1. 首次启动生成 `config/numen_shared/config.json`、`persona.md` 和 `presets/`。默认硅基流动方案可在启动服务端进程前设置 `NUMEN_SHARED_LLM_API_KEY`，或在 `config.json` 填入 `llm.api_key`。
2. 编辑 `persona.md`，执行 `/numen shared reload`。下一服务器刻召唤。用 `/numen shared status` 查看状态，在公屏说话或回答 AskUserQuestion。
3. 需要朗读时保持 `voice.enabled` 和 `voice.tts.enabled` 开启并配置 TTS。`voice.audio_distance` 默认 48 格，控制服务端分发范围。STT 默认关闭，允许好友按键说话时需配置识别服务并显式开启 `voice.stt.enabled`。

**开放服务器前请检查权限。** 默认 `companion.permission_preset` 为 `observe`。`factory` 可能触发授权请求，独立服无人确认时会等待约 2 分钟。`bypass` 放行工具权限，使用前请评估风险。`allowed_players: []` 允许所有真人发指令，建议在 `companion.allowed_players` 填入可信玩家名或 UUID。回复仍对全服可见。不要公开含 Key 的配置文件。

### 独立服配置

- 配置使用完整的 schema 1。缺字段、未知字段、类型或范围错误会拒绝重载。先按需复制 `presets/` 下的只读模板内容到 `config.json`，再填写参数。模板只在缺失时创建。升级时先备份旧配置和模板，在空目录生成本版模板后逐项迁入配置。
- `companion.name` 使用 3–16 位英文字母、数字或下划线。`owner_namespace` 决定虚拟主人的 UUID，改变它或名字可能召唤另一只同伴。可在同目录放入 Numen 签名皮肤 `skin.json`，包含 `variant`、`value`、`signature` 和 Base64 的 `png`。服务端交给 Numen 验签。
- `llm`、`voice.stt`、`voice.tts` 各自优先使用 `api_key_env` 对应的非空环境变量，再用自己的 `api_key`。另两个默认变量是 `NUMEN_SHARED_STT_API_KEY` 和 `NUMEN_SHARED_TTS_API_KEY`。语音服务未填 Key 且与 LLM 的协议、主机和端口一致时才共用 LLM Key。远程地址默认要求 HTTPS，只有明确设置该服务的 `allow_insecure_http` 才接受远程 HTTP。回环地址可用 HTTP。
- LLM、STT、TTS 分别检查 Key。无鉴权本地服务使用 `localhost`、`127.0.0.1` 或 `[::1]` 时可留空。非回环服务缺 Key 时只阻止该服务发请求，用 `/numen shared status` 查看缺失项。
- `max_tokens: null` 省略模型输出上限。显式设置时须为不超过 `context_window` 的正整数。`reasoning_effort` 默认 `auto`，也可选 `none`、`minimal`、`low`、`medium`、`high`、`xhigh`、`max`，须由模型支持。
- `initiative` 范围为 1–10。`idle_nudge_seconds` 控制指数退避的空闲提醒，`dormant_after_ticks` 指无人在线时的自动休眠等待，两项分别设为 0 可关闭。联机 Lua 指南可用 `include_party_guide` 关闭。
- 文字默认合并 400 ms，语音 1400 ms，最长 4000 ms。已有回合执行工具时，新发言先暂存。回合结束后默认再等 600 ms。喊停词默认同时停止思考，`interrupt_halts_brain: false` 仅停播并清空待合并输入。`interrupt_keywords: []` 关闭喊停。
- 多人时 `wake_keywords: []` 让所有允许的玩家免唤醒词说话。填入关键词后按玩家分别计时，默认 20 秒内可继续发言。先识别语音再判断唤醒词。`voice.stt.corrections` 按字面替换识别文本，例如 `{"方快":"方块"}`。

| 模板 | 服务与注意事项 |
| --- | --- |
| `siliconflow-all-in-one.json` | DeepSeek-V3、SenseVoiceSmall、CosyVoice2-0.5B 共用硅基流动 |
| `deepseek-siliconflow-fish.json` | 分别配置三个服务的 Key。将 `fish_reference_id` 换成音色 ID 或 fish.audio/m/ 音色链接 |
| `openai-official.json` | GPT、Whisper 和 OpenAI TTS |
| `local-gateway-ollama.json` | 本地 OpenAI 兼容网关示例。按实际部署修改模型、端口及独立语音服务 |

语音识别上传 16 kHz 单声道 WAV 至 `/v1/audio/transcriptions`。语音合成使用 `/v1/audio/speech` 或 Fish Audio 的 `/v1/tts`，服务须返回 PCM WAV。模型、语音和工具可用性、费用由配置的服务决定。发送给模型的内容可能包括公屏、语音转写和游戏状态。请提前告知玩家数据流向。静音仅关闭朗读。

## 指令

`/numen shared status` 对所有玩家开放。其余操作使用 Numen 管理员权限（房主或 OP 4）。

| `/numen shared` 子命令 | 局域网 / 单人 | 独立服务端 |
| --- | --- | --- |
| `status` | 查看大脑接入、声线、空闲提醒、对话与合成状态 | 查看在线、对话、缓冲、语音和缺失的 Key |
| `nudge on` / `nudge off` | 开关本次游戏的空闲提醒，默认开启。同维度有真人且同伴空闲时，提醒间隔从 18 秒逐步增至 180 秒 | 在 `config.json` 设置 `companion.idle_nudge_seconds` 后执行 `reload`，设为 0 关闭 |
| `stop` | 清空所有共享输入，打断共享伴侣的原生思考，立即停止朗读 | 清空输入、中断思考、立即停止朗读。下次发言可继续 |
| `mute` / `unmute` | 仅切换共享 3D 朗读，保留语音输入、文字和其他伴侣的原生朗读 | 关闭或恢复朗读，保留文字和麦克风 |
| `reload` | 提示在 `R` 键面板管理 | 先验证文件，失败保留运行态。成功则重新打开座席并重置当前回合 |
| `summon` / `rest` | 提示在 `R` 键面板管理 | 下个服务器刻召唤，或立即手动休眠。手动休眠后须再次召唤或重载 |

## 构建

用 JDK 21 启动 Gradle，安装 JDK 17。需要时设置 `JAVA_HOME`、`JDK17_HOME` 和 `JDK21_HOME`。依赖来自 Maven Central、Fabric 和 [numen-maven](https://github.com/Dwinovo/numen-maven)。

```sh
./gradlew clean :core:test :fabric-1.20.1:check :fabric-1.21.1:check :forge-1.20.1:check :neoforge-1.21.1:check
```

`core` 是 Java 17，HTTP 单测只使用 JDK 回环服务器，需要本地端口绑定权限。四个加载器模块共编 `fabric-common`（Fabric 使用 Loom 1.14.10，Forge 1.20.1 使用 ModDev LegacyForge 2.0.141 自动 SRG 重混淆，NeoForge 1.21.1 使用 ModDev 2.0.141），Numen 0.1.8-beta 仅供编译。构建会校验字节码版本、`pack.mcmeta`、`MixinConfigs` 和打包内容。每个 `<loader>-<游戏版本>/build/libs/` 下只有一个含核心类的成品 jar。大脑桥接使用 Numen 内部座席接口，升级 Numen 后需复测召唤、工具调用和打断。
