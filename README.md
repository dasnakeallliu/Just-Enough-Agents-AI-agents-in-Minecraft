# Just Enough Agents (JEA)

**In-game AI Agents for Minecraft** — BYOK multi-provider LLMs, Local MCP Server & Agent Bridge, Floating Sight HUD, Jade & JEI/EMI integration, live Crafting Tree solver with modded storage support, interactive Visual Graphs, Task Tracker, `SKILL.md` manager, and safe `.mcfunction` & ComputerCraft Lua script generation. It surports most model providers but I only tested Deepseek and Gemini since I am in hong kong and Anthropic/OpenAI blocked my region even deployed VPN 

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

![Just Enough Agents Demo](assets/demo.gif)

---

## Supported Minecraft Versions

All eight versions live in this monorepo and are licensed under the **MIT License**:

| Minecraft Version | Mod Loader | Java | Status | Directory |
| :--- | :--- | :--- | :--- | :--- |
| **1.7.10** | Forge `10.13.4.1614` (GTNH / RFG) | Java 8 | Active | [`forge-1.7.10/`](forge-1.7.10/) |
| **1.12.2** | Forge `14.23.5.2860` | Java 8 | Active | [`forge-1.12.2/`](forge-1.12.2/) |
| **1.16.5** | Forge `36.2.42` | Java 8 | **Legacy / feature-frozen** | [`forge-1.16.5/`](forge-1.16.5/) |
| **1.20.1** | Forge `47.3.22` | Java 17 | Active | [`/` (repository root)](./) |
| **1.21.1** | NeoForge `21.1.77` | Java 21 | Active | [`neoforge-1.21.1/`](neoforge-1.21.1/) |
| **26.1.2** | NeoForge `26.1.2.130` | Java 25 | Active | [`neoforge-26.1.2/`](neoforge-26.1.2/) |
| **26.4** | NeoForge `26.4.0.34-beta` | Java 25 | Active | [`neoforge-26.4/`](neoforge-26.4/) |
| **26.4.1** | NeoForge `26.4.1.3-beta` | Java 25 | Active | [`neoforge-26.4.1/`](neoforge-26.4.1/) |

> **1.16.5 is legacy and feature-frozen.** It remains available for existing users, but new features and feature-parity work are no longer planned for this version. Maintenance is limited to critical crash, security, and compatibility fixes. See [`forge-1.16.5/README.md`](forge-1.16.5/README.md) for the support policy.

---

## Key Features

- **BYOK Multi-Provider LLMs & 100% Local AI** — Updated December 2026 presets for **OpenAI** (`gpt-6-luna`, `gpt-6.2-sol`, `gpt-6.3-astra`, `gpt-6.1-terra`), **Google Gemini** (`gemini-4-hydrogen`, `gemini-4-neon`, `gemini-4-carbon`, `gemini-3.8-flash`), **Anthropic Claude** (`claude-sonnet-5-5`, `claude-opus-5-5`, `claude-haiku-5-5`, `claude-fable-5-2`), **DeepSeek** (`deepseek-flash`, `deepseek-v4-pro`), **Grok (xAI)** (`grok-4.7`, `grok-4.3`, `grok-4.20-beta`), **Kimi (Moonshot)** (`k3.1-pro-highspeed`, `k3.1-pro`, `kimi-for-coding`), **Ollama / LM Studio / Custom OpenAI-compatible endpoints**, and **MCP Agent**.
- **Hardened Java 8 TLS 1.2/1.3 & Modern Root CAs (1.7.10)** — Enforces `TLSv1.3`/`TLSv1.2`, SNI, and HTTPS hostname verification with a bundled 14-CA modern root store (`ISRG Root X1/X2`, Google GTS, DigiCert G2/G3, GlobalSign, Sectigo, USERTrust) so legacy 1.7.10 Java 8 runtimes connect cleanly to modern APIs.
- **GregTech (GT5 / GTNH & GTCE / GTCEu) Support** — Metadata-qualified MetaItem keys (`modid:name@meta`), GT5/BartWorks ore TileEntity (`mMetaData` / NBT `"m"`) & OreDictionary tag inspection, MetaTileEntity multiblock formed/incomplete detection, GT machine recipe indexing, and Neutronium/recycling-safe crafting trees.
- **Isolated API Key Storage** — Personal keys are saved strictly outside `config/` in `<gameDir>/jeaApi_PRIVITE_DO_NOT_SHARE` (with env var fallback), so CurseForge & Modrinth modpack exports never leak secrets.
- **Floating Sight HUD & Jade / NEI / JEI / EMI Integration** — Look at any block or entity (or hover any item in NEI, JEI, EMI, or your Inventory) and press **`K`** to ask the AI or **`C`** to compute its crafting tree. Integrates cleanly with **Jade & Jade Addons** and **GTNH NEI**.
- **Live Crafting Tree & Storage Aggregation** — Solves recipes directly from the live `RecipeManager` / `CraftingManager` (including KubeJS / CraftTweaker / MineTweaker3 / GroovyScript) and subtracts items already stored in Player Inventory, nearby containers, **AE2**, **Refined Storage**, **Mekanism QIO**, **Occultism**, and third-party `JeaStorageAdapter`s.
- **Interactive Visual Graphs & Corner HUDs** — Pan/zoom dependency and tech-tree graphs inside the **Graph** tab plus optional pinned top-right **Task Tracker** and bottom-right **Mini-Graph** HUD windows.
- **25 Built-In Agent Tools** — Live world/target inspection, recipe & ore-dictionary lookup, multiblock & loot table inspection, quest book & modpack script inspection (**Better Questing**, **FTB Quests**, **HQM**, `jeapack.md`, KubeJS, CraftTweaker, GroovyScript, GT5/GTCE worldgen), crafting tree solver, visual graph generation, waypoint posting, and more.
- **Safe Script Generation & 3-Tier Action Modes** — Safely propose `.mcfunction` datapack scripts, Minecraft commands, and **ComputerCraft (CC: Tweaked)** Lua scripts with `ScriptSafetyClassifier`, `PathSandbox`, and configurable **`ASK` / `AUTO_SAFE` / `TURBO`** modes.
- **Fair-Play Anti-Cheat Guard** — Automatically enforces line-of-sight restrictions in Survival/Adventure mode without OP (preventing X-Ray/ESP leaks), with an optional strict-mode override for modpack authors.
- **Built-In Local MCP Server (`127.0.0.1:25580/mcp`)** — Connect external MCP agents (Claude Desktop, Cursor, Antigravity, GrokBot, custom scripts) to inspect the live Minecraft world and chat directly with the player via `get_player_messages` & `reply_to_player`.
- **Reusable `SKILL.md` System** — Drop custom instruction skills in `<gameDir>/jea_local/skills/<skill-name>/SKILL.md` and toggle them live in the **Skills** tab.
- **Developer Addon API (`com.justenoughagents.api`)** — Register custom AI tools, storage adapters, dynamic prompt context providers, and visual graphs from any Forge or NeoForge mod.

---

## Quick Start

1. Drop the JEA `.jar` matching your Minecraft version and mod loader into your `mods/` folder.
2. Launch Minecraft and press **`J`** (or open **Mods → Just Enough Agents → Config**).
3. In the **Settings** tab, select your LLM provider, choose a model, and enter your API key (or point **Custom / Ollama** to `http://127.0.0.1:11434/v1`).
4. Point your crosshair at any block/entity (or hover an item in JEI/EMI) and press:
   - **`K`** — Quick Ask AI
   - **`C`** — Calculate Crafting Tree
   - **`J`** — Open Full JEA UI (Chat, Graph, Actions, Settings, Skills)
   - **`H`** — Toggle Floating Sight HUD

---

## Documentation

- **[Configuration & Setup Tutorial](docs/CONFIGURATION.md)** — Providers, private API key isolation, Ollama local setup, client/server/modpack TOML configs, `jeapack.md`, `SKILL.md`, Local MCP Server setup, keybinds, and `/jeac` & `/jea` commands.
- **[Developer & Addon API Reference](docs/DEV_API.md)** — `JeaRegisterEvent`, `JeaApi`, `JeaAddonTool`, `JeaStorageAdapter`, `JeaContextProvider`, `pushVisualGraph`, cross-version event bus guide, and Local MCP JSON-RPC 2.0 endpoints. (Also see [ADDON_API.md](ADDON_API.md) for the concise 1.20.1 quick reference.)

---

## Building from Source

Each version directory is a standalone Gradle project. Run the Gradle wrapper inside the target version directory:

```bash
# Minecraft 1.7.10 Forge (RetroFuturaGradle / GTNH)
cd forge-1.7.10 && ./gradlew.bat build

# Minecraft 1.12.2 Forge
cd forge-1.12.2 && ./gradlew.bat build

# Minecraft 1.16.5 Forge (legacy / feature-frozen)
cd forge-1.16.5 && ./gradlew.bat build

# Minecraft 1.20.1 Forge (repository root)
./gradlew.bat build

# Minecraft 1.21.1 NeoForge
cd neoforge-1.21.1 && ./gradlew.bat build

# Minecraft 26.1.2 NeoForge
cd neoforge-26.1.2 && ./gradlew.bat build

# Minecraft 26.4 NeoForge
cd neoforge-26.4 && ./gradlew.bat build

# Minecraft 26.4.1 NeoForge
cd neoforge-26.4.1 && ./gradlew.bat build
```

Compiled mod JARs are output to `<version-dir>/build/libs/`.

---

## License

This project is licensed under the **MIT License** — see the [LICENSE](LICENSE) file for details.
