<div align="center">

<img src="fabric-common/src/main/resources/assets/numen_shared/icon.png" alt="Numen Shared" width="128">

# Numen Shared

[中文](README.md) · **English** · 1.0.0-beta.3 · Fabric / Forge 1.20.1 · Fabric / NeoForge 1.21.1 · Numen 0.1.8-beta · MIT

</div>

**Press `R`, open your companion’s profile and switch Share Mode to Party Text or Party Shared (+ 3D Voice).** Friends can now talk to your [Numen](https://github.com/Dwinovo/minecraft-numen) companion in public chat. Single-player and LAN worlds use your native companion automatically. Dedicated servers use [headless mode](#dedicated-server-headless-mode).

## LAN setup

1. Install Numen Shared on the host. Friends who want voice also install the matching extension. Friends without it automatically use public text chat. See [Installation](#installation).
2. Press `R`, select your companion, enable voice and bind a voice in **Settings → Voice**. Choose a provider and key in **Settings → Voice Input**. Select the sharing mode in the companion profile. Check the startup message or run `/numen shared status`.
3. The host keeps Numen’s native `R / Y / V` controls. Friends hold `B` to talk and release to submit up to 15 seconds of audio. Rebind the key in Controls. A live HUD pill shows recording progress. The final transcript appears in chat. Replies appear in chat and in a bubble above the companion, with 3D audio that follows the companion.

| Share Mode | What happens |
| --- | --- |
| Off (default) | Clears shared queues and leaves the native companion running |
| Party Text | Accepts public chat and sends replies to teammates. Native host playback continues |
| Party Shared (+ 3D Voice) | Adds push-to-talk and spatial playback for friends with the extension |

The host’s model, keys, skin, persona, reasoning stream and voice settings stay in use. LAN worlds need no separate configuration or virtual owner and do not create `config/numen_shared/`. Numen saves the sharing mode in its roster. Share companions whose brains run on the host. The host cannot read a guest’s local brain or keychain.

- **Addressing companions.** Type `@Aria follow me` or use a full name anywhere in the message. Matching ignores case. Name several to address them together. Otherwise the nearest companion in your dimension responds, or the first in the list if all are elsewhere. Voice targets only companions in voice mode. Disabling sharing or replacing a seat during recognition invalidates the original target. Say `stop`, `shut up`, `闭嘴`, `停一下` or `别说了` to interrupt and clear speech immediately.
- **Playback.** The extension handles only the host’s voice-shared companions and never writes Numen’s `ui.json`. Each sentence is synthesized once. The host plays local 24 kHz mono PCM directly. Friends receive IMA-ADPCM over the game connection. Each companion speaks in order with a 250 ms gap. Tool turns append to the queue. Synthesis and playback each have an eight-sentence limit. Congestion or synthesis timeouts can drop audio while text replies remain available.
- **Range.** Default hearing range is 48 blocks in the same dimension. Use the game’s Voice slider. Companions watch teammates within 32 blocks and ignore friendly fire. Numen handles danger to the owner.
- **Privacy.** All real players can see shared text replies, including those prompted from the native panel. The host’s providers may receive public chat, push-to-talk audio, transcripts and game state. Tell players first and turn sharing off before private conversations.

## Installation

1. Install the matching loader and Numen `0.1.8-beta` on both sides:
   - **Fabric 1.20.1 / 1.21.1**: Fabric Loader `>=0.18.1` + matching Fabric API;
   - **Forge 1.20.1**: Forge `>=47` (Java 17);
   - **NeoForge 1.21.1**: NeoForge `>=21.1` (Java 21).
   Use Java 17 for Minecraft 1.20.1 and Java 21 for 1.21.1.
2. Put the matching Numen Shared jar in the host’s or dedicated server’s `mods/` directory and restart. Friends who want voice install the same extension. They need no API keys.
3. Voice uses the existing Minecraft TCP connection. No separate voice mod or UDP tunnel is required. With FRP, forward only the game’s TCP port. A protocol mismatch switches the connection to public text chat.

### Modpack compatibility

Use the Fabric 1.20.1 build with Homestead 1.20.1, the Forge 1.20.1 build with Forge 1.20.1 modpacks, and the NeoForge 1.21.1 build with NeoForge 1.21.1. On dedicated servers, Numen Shared waits until the first server tick to summon the companion to avoid a crash during Xaero's Minimap initialization. With Sound Physics Remastered, if speech sounds muffled through walls, compare it at close range in the same dimension with a clear line of sight, then check the client's sound occlusion settings.

## Dedicated server headless mode

A dedicated server automatically runs a headless brain with a virtual owner managed by `NumenBrainBridge`. The server holds the keys and can stay online without a client. The default companion is Aria.

1. Start the server to generate `config/numen_shared/config.json`, `persona.md` and `presets/`. For the default SiliconFlow preset, set `NUMEN_SHARED_LLM_API_KEY` before starting the process or fill in `llm.api_key` in `config.json`.
2. Edit `persona.md` and run `/numen shared reload`. The server summons the companion on the next tick. Check `/numen shared status`. Use public chat to speak and to answer AskUserQuestion prompts.
3. For playback, leave `voice.enabled` and `voice.tts.enabled` on and configure TTS. The server sends audio within `voice.audio_distance` (48 blocks by default). STT is off by default. Configure the recognition provider and enable `voice.stt.enabled` to accept push-to-talk.

**Review access before opening a public server.** The default `companion.permission_preset` is `observe`. With `factory`, a permission prompt may wait about two minutes on a headless server with nobody to approve it. Review the risks before using `bypass`, which grants tool permissions. The default `allowed_players: []` lets every real player issue commands. List trusted names or UUIDs in `companion.allowed_players`. Replies remain visible to everyone. Keep server credentials private.

### Dedicated server settings

Copy the contents of a read-only preset into `config.json` and edit the copy. Use the complete schema version 1. Missing, unknown and invalid fields prevent a reload. Existing presets are never overwritten. When upgrading, back up your files and migrate settings into a fresh template generated in an empty configuration directory.

| Preset | Services |
| --- | --- |
| `siliconflow-all-in-one.json` | DeepSeek-V3, SenseVoiceSmall and CosyVoice2-0.5B with one SiliconFlow key |
| `deepseek-siliconflow-fish.json` | Separate DeepSeek, SiliconFlow STT and Fish Audio credentials. Replace `fish_reference_id` with a voice ID or fish.audio/m/ URL |
| `openai-official.json` | GPT, Whisper and OpenAI TTS |
| `local-gateway-ollama.json` | Local OpenAI-compatible gateway with separately hosted STT and TTS. Adjust models and ports |

- Each service first checks its own nonempty environment variable, then its plaintext key. The other default variables are `NUMEN_SHARED_STT_API_KEY` and `NUMEN_SHARED_TTS_API_KEY`. An empty speech key inherits the LLM key only for the same scheme and authority. Use HTTPS outside loopback unless explicitly opting into `allow_insecure_http` for that service.
- LLM, STT and TTS check credentials independently. You can leave keys empty for unauthenticated gateways on `localhost`, `127.0.0.1` or `[::1]`. A missing key blocks requests only for the affected non-loopback service. Check `/numen shared status` for missing keys.
- `llm.max_tokens: null` omits the output cap. Positive limits must fit the context window. Choose a supported `reasoning_effort` from `auto`, `none`, `minimal`, `low`, `medium`, `high`, `xhigh` or `max`.
- Use a 3–16 character Minecraft name. Changing the name or `owner_namespace` may select a different companion. Optional `skin.json` uses a signed Numen skin profile with `variant`, `value`, `signature` and Base64 `png`. Numen checks the signature.
- `initiative` ranges from 1 to 10. Set `idle_nudge_seconds` or `dormant_after_ticks` to zero to disable idle reminders or automatic rest respectively. Disable the multiplayer Lua notes with `include_party_guide: false`.
- Chat and speech collect for 400 and 1400 ms by default, with a 4000 ms maximum window. During a tool run, new messages wait for the run to finish. The default post-turn delay is 600 ms. An empty `interrupt_keywords` list disables stop phrases. With `interrupt_halts_brain: false`, a stop phrase clears buffered input and stops speech while the brain continues.
- An empty `wake_keywords` list disables filtering even in multiplayer. With keywords, each player gets a separate follow-up window of 20 seconds by default. STT precedes keyword matching. Use `voice.stt.corrections` for literal text replacements.

STT sends mono 16 kHz WAV to `/v1/audio/transcriptions`. TTS expects PCM WAV from `/v1/audio/speech` or Fish Audio `/v1/tts`. Check model availability, tool support and pricing with each provider. Tell players that configured services may receive microphone audio, public messages, transcriptions and game state. Muting affects playback only.

## Commands

Everyone can run `/numen shared status`. The remaining commands require Numen administrator permissions (world host or OP level 4).

| Subcommand under `/numen shared` | LAN / single-player | Dedicated server |
| --- | --- | --- |
| `status` | Show seat, voice binding, idle reminders, conversation and synthesis state | Show presence, input state, pending count, voice mode and missing keys |
| `nudge on` / `nudge off` | Toggle idle reminders for this session (on by default). With a real player in the same dimension, intervals increase from 18 to 180 seconds while idle. | Set `companion.idle_nudge_seconds` in `config.json` and run `reload`. Use 0 to disable. |
| `stop` | Clear all shared inputs, abort native turns for shared companions and stop speech immediately | Clear input, abort the turn and stop speech immediately. Speak again to resume |
| `mute` / `unmute` | Toggle shared 3D playback only. Voice input, text and other companions’ native playback stay on | Toggle speech output while keeping text and microphones |
| `reload` | Directs you to the `R` panel | Validate before replacing the current session. A successful reload resets the turn and reopens the seat |
| `summon` / `rest` | Directs you to the `R` panel | Summon at the next server tick or rest until summoned or reloaded |

## Build

Launch Gradle with JDK 21 and install JDK 17. Set `JAVA_HOME`, `JDK17_HOME` and `JDK21_HOME` as needed.

```sh
./gradlew clean :core:test :fabric-1.20.1:check :fabric-1.21.1:check :forge-1.20.1:check :neoforge-1.21.1:check
```

Core targets Java 17. HTTP tests require a JDK loopback server and no API keys. All four loader modules share `fabric-common` (Loom 1.14.10 for Fabric, ModDev LegacyForge 2.0.141 with SRG reobfuscation for Forge 1.20.1, ModDev 2.0.141 for NeoForge 1.21.1). Numen 0.1.8-beta is a compile-only dependency. The build verifies class versions, `pack.mcmeta`, `MixinConfigs` and dependency exclusions. Each `<loader>-<game version>/build/libs/` contains a single release jar including core. The bridge relies on internal Numen seat APIs. Retest summoning, tool runs and interruption after upgrading Numen.
