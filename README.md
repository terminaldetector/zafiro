<div align="right">

[中文](README_CN.md) | [Release](https://github.com/terminaldetector/zafiro/releases/latest)

</div>

<p align="center">
  <img src="https://github.com/niki914/zafiro/blob/main/res/brand/zafiro_social_preview_with_g2.png?raw=true" alt="zafiro"/>
</p>

<p align="center">
  <a href="https://github.com/terminaldetector/zafiro/releases/latest">
    <img src="https://img.shields.io/github/v/release/niki914/zafiro?color=a1168e&include_prereleases&logo=github&style=for-the-badge&labelColor=700f63" alt="release"/>
  </a>
  <a href="https://github.com/terminaldetector/zafiro/releases">
    <img src="https://img.shields.io/github/downloads/niki914/zafiro/total?color=ff9500&style=for-the-badge&logo=github&labelColor=a6660d" alt="downloads"/>
  </a>
  <a href="https://github.com/terminaldetector/zafiro/stargazers">
    <img src="https://img.shields.io/github/stars/niki914/zafiro?color=ffff00&style=for-the-badge&labelColor=a1a116&logo=github" alt="stars"/>
  </a>
  <a href="https://deepwiki.com/niki914/zafiro">
    <img src="https://img.shields.io/badge/Ask-DeepWiki-2563EB?style=for-the-badge&logo=data:image/svg+xml;base64,PHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCAyNCAyNCIgZmlsbD0id2hpdGUiPjxwYXRoIGQ9Ik0xMiAyQzYuNDggMiAyIDYuNDggMiAxMnM0LjQ4IDEwIDEwIDEwIDEwLTQuNDggMTAtMTBTMTcuNTIgMiAxMiAyem0xIDE3aC0ydi0yaDJ2MnptMi4wNy03Ljc1bC0uOS45MkMxMy40NSAxMi45IDEzIDEzLjUgMTMgMTV2MWgtMnYtMWMwLTEuMS40NS0yLjEgMS4wNy0yLjczbDEuMi0xLjJjLjM3LS4zNi41OS0uODYuNTktMS40MSA0IDAtMS43OS0xLjc5LTQuMTRzLTMuOTUgMS41MS00LjA4IDMuNTloLTEuOTRDNS4yIDcgOC4yNCA1IDEyIDVzNi45OCAyLjggNyA2YzAgMS4xMy0uNDUgMi4xNi0xLjkzIDMuMjV6Ii8+PC9zdmc+&labelColor=1d4ed8" alt="Ask DeepWiki"/>
  </a>
  <br/>
  <img src="https://img.shields.io/badge/Kotlin-113.9k-a503fc?logo=kotlin&logoColor=white&style=for-the-badge&labelColor=6b02a3" alt="kotlin lines"/>
  <a href="https://app.codacy.com/gh/niki914/zafiro/dashboard?utm_source=gh&utm_medium=referral&utm_content=&utm_campaign=Badge_grade">
    <img src="https://img.shields.io/badge/Codacy-Grade%20A-50f270?style=for-the-badge&logo=codacy&logoColor=white&labelColor=07ab4e" alt="Codacy"/>
  </a>
</p>

## What is Zephyr?

Zephyr is an intelligent [BYOK](https://www.ibm.com/think/topics/byok) Agent with elegant UI design, running on Android.

Zephyr is more than just a chatbot—it can perform tasks across apps through Phone-Use, with full support for Skills, MCP, and memory. It can also run Shell and Python 3 natively and wrap tools on its own to perform tasks such as web search and file downloads, or connect to a remote dev machine via SSH.

### Background and voice workflows

Zephyr runs authorized app sessions on a conversation-owned virtual display. The user can open its preview when needed. Accessibility reads and requested screenshots use that display even when Zephyr is in the background. An app must be running on the virtual display before Zephyr can read it. Apps already active on the main display can reject the launch.

Voice requests from supported Android assistants enter the resident agent service. The notification provides a stop control and approval prompts. For app workflows, the agent can search the accessibility tree, request a bounded snapshot with `max_chars`, or take a screenshot on demand. Long conversations use the runtime's context compaction.

### Demo

https://github.com/user-attachments/assets/4e8ca8cd-87db-4c41-9804-42c254d71ea7

<p align="middle">
  <img src="https://github.com/niki914/zafiro/blob/main/res/screenshots/1.png?raw=true" width="13%" />
  <img src="https://github.com/niki914/zafiro/blob/main/res/screenshots/2.png?raw=true" width="13%" />
  <img src="https://github.com/niki914/zafiro/blob/main/res/screenshots/3.png?raw=true" width="13%" />
  <img src="https://github.com/niki914/zafiro/blob/main/res/screenshots/4.png?raw=true" width="13%" />
  <img src="https://github.com/niki914/zafiro/blob/main/res/screenshots/5.png?raw=true" width="13%" />
  <img src="https://github.com/niki914/zafiro/blob/main/res/screenshots/6.png?raw=true" width="13%" />
  <img src="https://github.com/niki914/zafiro/blob/main/res/screenshots/7.png?raw=true" width="13%" />
</p>

## Installation

[Download here](https://github.com/terminaldetector/zafiro/releases/latest) or [build from source](#build-from-source)

## Core Capabilities

### Agent System

- **Out-of-the-Box** - built-in BYOK support for OpenAI, Anthropic, Google Gemini, DeepSeek, OpenRouter, etc.
- **Extend as Needed** - full support for Skills, MCP, memory and a workspace — extend it your way
- **CodeMode** - advanced progressive tool discovery on demand and chained tool calls, at lower cost
- **Safety & Privacy** - sensitive data masking and per-command safety checks
- **Agentic** - inspect context window usage, rewind, fork, "/" recommendations and more
- **Local-first** - keep your sessions local with safe backup & restore
- **Expose as MCP** - expose Zephyr as an MCP server to your coding agents

### Phone-Use

- **Screen Interaction** - open apps, pick music, order food — all done for you, in the background
- **Virtual Display ([Shizuku](https://github.com/rikkaapps/shizuku) required)** - tasks run silently in the background while your foreground stays untouched
- **Stability** - leverages a11y trees, screenshots and many other ways to get the job done

### Tooling

- **Shell & SSH** - run shell commands and connect to a machine like [Termux](https://github.com/termux/termux-app)
- **Dynamic Hooks (Root required)** - write Xposed code for your apps to easily remove ads and customize as needed
- **Python** - run Python 3 natively on your device
- **Quick text actions** - let Zephyr handle tasks for you in just one click
- **Android** - send notifications, launch apps, and open URLs smoothly
- **Extendable tool set** - web search, web page reading, and more tools built by Py-Meta-Tool

### Modern UI Design Language

- **[Material 3 Expressive](https://m3.material.io/) & Apple Liquid Glass** - your customized UI
- **Multilingual Support** - English, 中文, 日本語, Español, Русский and RTL languages
- **Background Interaction** - sleek floating bubble and notification tray UI to follow up on every task

### Voice Assistant Takeover (Root required)

Through the [LSPosed](https://github.com/lsposed/lsposed) framework, Zephyr can take over your system voice assistant — wake Breeno or XiaoAi, and Zephyr answers the questions.

Flexible settings let you decide when to invoke Zephyr and when to fall back to your default assistant.

<details>
<summary>Demos</summary>

<table align="center" width="100%">
  <tr>
    <th width="50%" align="center">Breeno</th>
    <th width="50%" align="center">XiaoAi</th>
  </tr>
  <tr>
    <td width="50%" align="center"><img src="https://github.com/niki914/zafiro/blob/main/res/takeover/breeno__termux.gif?raw=true" alt="ColorOS Breeno voice assistant takeover demo" width="80%" /></td>
    <td width="50%" align="center"><img src="https://github.com/niki914/zafiro/blob/main/res/takeover/hyper__intro.gif?raw=true" alt="HyperOS XiaoAi voice assistant takeover demo" width="80%" /></td>
  </tr>
</table>

</details>

## Community

- [Telegram](https://t.me/+ZPX2xtSl6RwyZGNl) — discuss, ask questions, give feedback
- [GitHub Issues](https://github.com/terminaldetector/zafiro/issues) — report bugs or request features

When reporting an issue, please include as much detail as possible: phone model and Android version, system voice assistant and its version, Zephyr version, steps to reproduce, and screenshots or screen recordings.

## Sponsorship

We welcome sponsorships through the following channels:

- [Afdian](https://afdian.com/a/niki914)

## Tech Stack

| Category         | Technology                                                                   |
|------------|----------------------------------------------------------------------|
| Language         | [Kotlin](https://kotlinlang.org/)                                    |
| UI Framework      | [Jetpack Compose](https://developer.android.com/jetpack/compose)     |
| Design Language       | [Material Design 3 Expressive](https://m3.material.io/)              |
| Liquid Glass       | [Android Liquid Glass](https://github.com/Kyant0/AndroidLiquidGlass) |
| Agent Runtime  | [Okia](https://github.com/niki914/okia)                              |
| Python Runtime | [Chaquopy](https://chaquo.com/chaquopy/)                             |
| System Takeover       | [LSPosed](https://github.com/lsposed/lsposed) + [Xposed API](https://api.xposed.info/reference/packages.html)           |
| Terminal / SSH   | [libterm](https://github.com/niki914/libterm)                        |
| G2 Rounded Corners | [Capsule](https://github.com/Kyant0/Capsule)                         |

## Site checks and direct routing

Open **Settings → Site check** in Zephyr and choose Chromium (Android WebView) or Firefox (GeckoView). To open an HTTPS site using a separate direct route, build and install both apps with the same signing key:

```bash
./gradlew :app:assembleDebug :direct-browser:assembleDebug
```

In your VPN app, exclude only **Zephyr Direct** (`com.terminaldetector.zephyr.direct`) from the tunnel. Keep the VPN enabled, open Site check, and select **Open in Zephyr Direct**. Zephyr Direct asks you to confirm the host before loading it. If the VPN client cannot exclude apps, or Android blocks connections outside the VPN, the direct route is unavailable.

## Build from Source

> [!NOTE]
>
> Requirements
> 
> - Android Studio or Android SDK (platforms 36 and 37) with JDK 17
> - Python 3.11 available on the build machine
> - An Android 8+ device

1. Clone this repo: `git clone https://github.com/terminaldetector/zafiro.git`
2. Enter the project directory: `cd zafiro`
3. Build the debug APK: `./gradlew assembleDebug` (or install to device: `./gradlew installDebug`)
<details>
<summary>Release signing</summary>

Zephyr uses `com.terminaldetector.zephyr` and installs alongside Zafiro. Use a dedicated Zephyr release key for both Zephyr and Zephyr Direct. Keep the same key for future updates.

```bash
./gradlew :app:assembleRelease :direct-browser:assembleRelease -x :app:adbForward
```

Sign both APKs with the same key and verify them with `apksigner verify --print-certs`.

</details>

## Project Structure

```
./
├── accessibility/       # Accessibility screen driver: node tree extraction, gesture dispatch, virtual display
├── app/                 # Main app: Compose UI, AgentRuntimeService, Xposed hooks
├── business/            # Core business layer (separation of contracts and implementations)
│   ├── api/             # Public business contract interfaces
│   ├── agent/           # Agent core logic, conversation orchestration & state flow
│   ├── files/           # File attachments, document path resolution
│   ├── notification/    # Resident notification, foreground service & channel management
│   ├── permission/      # Unified permission manager (Root / Shizuku auto-granting, tool approval)
│   ├── application/     # Application management & lifecycle
│   ├── screen/          # Screen interaction contracts & DisplayPort abstraction
│   └── remote/          # Telemetry reporting & device profile
├── agent-runtime/       # Agent runtime: LLM invocation, Tool/Skill/MCP execution, Python runtime
├── xsettings/           # Lightweight configuration module (depended on by modules as needed)
├── store/               # Store persistence, IPC bridge (XIpcBridge)
├── ui-kit/              # Shared Compose components (Zafiro* primitives), ZafiroScreen shell, navigation
├── remote-view/         # Cross-process / floating RemoteView components
├── xposed-api/          # Xposed event types, shared constants (shared by main app and host process)
├── xposed-runtime/      # Xposed runtime, hook base classes
└── libs/
    ├── codemode/        # CodeMode sandbox (QuickJS) and progressive tool discovery engine
    ├── dex-compiler/    # On-device dex compiler (Java sources compiled to dex instantly)
    ├── logging/         # Logging library
    ├── okia/            # Okia Agent runtime base library
    ├── shizuku/         # Shizuku privileged API bindings & display service encapsulation
    └── libterm/         # Terminal library (multiple backends: libsu, shizuku, ssh, etc.)
```

## Contributing

Pull requests are welcome!

### Steps

1. Fork this project
2. Create a feature branch (`git checkout -b feat/your-feature`)
3. Commit your changes (`git commit -m 'feat: add your feature'`, following [Conventional Commits](https://www.conventionalcommits.org/en/))
4. Make sure all Git hooks pass
5. Push to the branch (`git push origin feat/your-feature`)
6. Open a Pull Request

### Using Your Coding Agent

Before contributing using coding agents like Codex, make sure they have read the project's [AGENTS.md](AGENTS.md).

## License

MIT — see [LICENSE](LICENSE).

<p align="center">
  Made with ❤️‍🔥 by <a href="https://github.com/niki914">niki914</a>
</p>
