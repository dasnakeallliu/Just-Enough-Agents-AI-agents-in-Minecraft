# Just Enough Agents (JEA) — Configuration & Setup Tutorial

This guide covers everything you need to configure **Just Enough Agents** as a player, server administrator, or modpack creator.

---

## Table of Contents

1. [Quick Start (In-Game Settings UI)](#1-quick-start-in-game-settings-ui)
2. [Private API Key Storage & Security](#2-private-api-key-storage--security)
3. [LLM Providers & Local Models (Ollama / LM Studio)](#3-llm-providers--local-models-ollama--lm-studio)
4. [Client Configuration (`justenoughagents-client.toml`)](#4-client-configuration-justenoughagents-clienttoml)
5. [Action Execution Modes & Safety](#5-action-execution-modes--safety)
6. [Server Configuration (`justenoughagents-server.toml`)](#6-server-configuration-justenoughagents-servertoml)
7. [Modpack Creator Guide (`justenoughagents-modpack.toml` & `jeapack.md`)](#7-modpack-creator-guide-justenoughagents-modpacktoml--jeapackmd)
8. [Custom AI Skills (`SKILL.md`)](#8-custom-ai-skills-skillmd)
9. [Local MCP Server & External AI Agents](#9-local-mcp-server--external-ai-agents)
10. [Keybinds & Commands Reference](#10-keybinds--commands-reference)

---

## 1. Quick Start (In-Game Settings UI)

1. Launch Minecraft with **Just Enough Agents** installed.
2. Press **`J`** in-game (or open **Mods → Just Enough Agents → Config**) to open the JEA main screen.
3. Click the **Settings** tab.
4. Choose your **Provider** (OpenAI, Gemini, Anthropic, DeepSeek, Grok, Kimi, Custom/Ollama, or MCP Agent).
5. Pick a preset **Model** (or type a custom model ID) and paste your **API Key** (not required for Ollama / local endpoints).
6. Click **Save** and start asking questions with **`K`** (Quick Ask on looked-at block/entity or hovered JEI/EMI item), **`C`** (Crafting Tree), or **`J`** (Full Chat / Graph / Tasks / Skills UI).

---

## 2. Private API Key Storage & Security

> [!IMPORTANT]
> JEA **never** writes your personal API keys or MCP bearer tokens into `config/*.toml`.

All secrets are isolated in a separate file at the root of your Minecraft instance directory:

```text
<gameDir>/jeaApi_PRIVITE_DO_NOT_SHARE
```

This ensures that exporting a CurseForge or Modrinth modpack (which bundles `config/` by default) **never accidentally leaks your API keys**.

### Environment Variable Fallback

If a key is not set in `jeaApi_PRIVITE_DO_NOT_SHARE`, JEA automatically falls back to standard environment variables:

| Provider | File Property Key | Environment Variable |
| :--- | :--- | :--- |
| **OpenAI** | `openai_api_key` | `OPENAI_API_KEY` |
| **Gemini** | `gemini_api_key` | `GEMINI_API_KEY` |
| **Anthropic** | `anthropic_api_key` | `ANTHROPIC_API_KEY` |
| **DeepSeek** | `deepseek_api_key` | `DEEPSEEK_API_KEY` |
| **Grok (xAI)** | `grok_api_key` | `XAI_API_KEY` |
| **Kimi (Moonshot)** | `kimi_api_key` | `MOONSHOT_API_KEY` |
| **Custom / Ollama** | `custom_api_key` | `JEA_CUSTOM_API_KEY` |
| **External MCP Token** | `mcp_external_bearer_token` | `JEA_MCP_TOKEN` |
| **Local MCP Server Token** | `mcp_server_auth_token` | *(file only)* |

---

## 3. LLM Providers & Local Models (Ollama / LM Studio)

### Built-in Cloud Providers

| Preset (`activeProvider`) | Default Base URL | Default Model |
| :--- | :--- | :--- |
| `OPENAI` | `https://api.openai.com/v1` | `gpt-6-luna` |
| `GEMINI` | `https://generativelanguage.googleapis.com/v1beta` | `gemini-3.8-flash` |
| `ANTHROPIC` | `https://api.anthropic.com/v1` | `claude-sonnet-5-5` |
| `DEEPSEEK` | `https://api.deepseek.com/v1` | `deepseek-flash` |
| `GROK` | `https://api.x.ai/v1` | `grok-4.7` |
| `KIMI` | `https://api.moonshot.cn/v1` | `kimi-k3.1-pro-highspeed` |

You can override any model ID in **Settings → Model Override** (or `modelOverride` in TOML) to use any model supported by your provider.

### Running 100% Locally with Ollama

1. Install [Ollama](https://ollama.com/) and pull a tool-calling capable model:
   ```bash
   ollama pull qwen3:8b
   ```
2. In JEA Settings:
   - **Provider:** `Custom / Ollama` (`CUSTOM_OPENAI`)
   - **Base URL:** `http://127.0.0.1:11434/v1` (default)
   - **Model:** `qwen3:8b` (or `qwen3-coder:7b`, `deepseek-r1:8b`, `gemma3:4b`, etc.)
   - **API Key:** *(leave blank)*

For **LM Studio** or **vLLM**, select `Custom / Ollama` and set `customBaseUrl` to your local OpenAI-compatible endpoint (for example, `http://127.0.0.1:1234/v1`).

---

## 4. Client Configuration (`justenoughagents-client.toml`)

Located at `<gameDir>/config/justenoughagents-client.toml`. Safe to share in modpacks.

```toml
[llm]
activeProvider = "OPENAI"
modelOverride = ""
customBaseUrl = ""
temperature = 0.3
maxTokens = 2048
maxAgentSteps = 6
requestTimeoutSeconds = 60
thinkingDepth = "MEDIUM"   # OFF, LOW, MEDIUM, HIGH
actionMode = "ASK"         # ASK, AUTO_SAFE, TURBO

[sightHud]
hudEnabled = true
hudJadeIntegration = true
hudShowTaskWindow = true
hudShowGraphWindow = true
hudOffsetX = 18
hudOffsetY = -12
inspectReach = 20.0
hudShowModName = true
hudResponseTtlSeconds = 30

[localMcp]
mcpEnabled = false
mcpPort = 25580
externalMcpUrl = "http://127.0.0.1:3000/mcp"
externalMcpBridgeTools = false
```

### Jade & Jade Addons Integration
When **Jade** is installed and `hudJadeIntegration = true`:
- JEA embeds its compact `[K] Ask AI · [C] Craft · [J] UI` hint directly inside Jade's tooltip and hides its duplicate floating card.
- Live Jade tooltip data (such as GregTech/Mekanism multiblock status, energy, fluids, and machine progress) is automatically passed to the AI when you ask about the looked-at block.

---

## 5. Action Execution Modes & Safety

JEA classifies every proposed command, `.mcfunction`, or ComputerCraft Lua script using `ScriptSafetyClassifier` and enforces path sandboxing (`PathSandbox`):

| Mode | Behavior |
| :--- | :--- |
| **`ASK`** *(default)* | Every proposed command or script is queued in the **Actions** tab (or `/jeac pending`) for manual approval before running or exporting. |
| **`AUTO_SAFE`** | Automatically runs/exports actions classified as **SAFE**; medium/high-risk actions still require manual approval. |
| **`TURBO`** | Automatically runs all non-blocked actions (hard-blocked destructive commands are still rejected). |

### Fair-Play Anti-Cheat Protection
In Survival or Adventure mode without OP/cheats, JEA automatically restricts world/entity scan tools (`scan_nearby_blocks`, `scan_nearby_entities`) to **direct line-of-sight** so the AI cannot leak hidden ores, buried chests, or unseen players/mobs.

---

## 6. Server Configuration (`justenoughagents-server.toml`)

Controls dedicated/integrated server `/jea` commands, OP gates, and storage scanning.

```toml
[serverAgent]
enableServerAgent = true
serverProvider = "OPENAI"
serverModel = ""
serverBaseUrl = ""
serverApiKey = ""           # Optional; falls back to provider env var

[safety]
allowScriptExport = true
allowCommandExecution = true
requiredOpLevel = 2         # Minimum OP level (0-4) to approve commands/exports
storageScanRadius = 16      # Radius (4-64 blocks) for container/storage scanning
maxCommandsPerBatch = 25    # Max commands per approved batch (1-100)
```

---

## 7. Modpack Creator Guide (`justenoughagents-modpack.toml` & `jeapack.md`)

Modpack authors can ship `<gameDir>/config/justenoughagents-modpack.toml` and a Markdown guide (`<gameDir>/jeapack.md`) to customize JEA for their pack:

```toml
[modpack]
modpackName = "GregTech: New Horizons Inspired"
modpackVersion = "1.0.0"
customSystemInstructions = "Always recommend checking voltage tiers before connecting GregTech cables."
jeapackGuidePath = "jeapack.md"
starterPrompts = [
    "Explain looked-at block|Explain what the block/entity I'm looking at is and how to use it.",
    "Craft Tree: Piston x4|Calculate the crafting tree for 4 minecraft:piston using my storage.",
    "Write CC Lua Monitor|Write a ComputerCraft Lua script that displays status on an attached monitor and call propose_cc_lua.",
    "Write .mcfunction|Write a safe Minecraft .mcfunction that announces a welcome title and call propose_mcfunction."
]

[gameplay]
enforceStrictFairPlay = false   # Force anti-X-Ray/ESP even for OP/Creative players
allowCommandProposals = true
allowComputerCraftLua = true
allowLocalMcpServer = true
disabledTools = []              # e.g. ["scan_nearby_blocks", "inspect_worldgen"]

[ui]
showInventoryJeaButton = true
showItemTooltipHints = true
```

### Creating `jeapack.md`
Place a Markdown file at `<gameDir>/jeapack.md` documenting your pack's custom progression tiers, disabled items, multiblock tips, or server rules. The AI can read it automatically via `read_modpack_guide` and inject pack context into answers.

---

## 8. Custom AI Skills (`SKILL.md`)

Players and modpack creators can add reusable agent instruction modules in:

```text
<gameDir>/jea_local/skills/<skill-name>/SKILL.md
```

Example `SKILL.md`:

```markdown
---
name: gregtech-helper
description: Voltage tier safety and ore-processing tips for GregTech.
---

# GregTech Helper Skill
- Always verify EU/t voltage tiers (LV/MV/HV/EV/IV/LuV) before recommending machines or cables.
- Check live recipes with `inspect_recipes` before listing crafting ingredients.
- Keep steps concise and include a visual graph for multi-step processing chains.
```

You can create, edit, enable, and disable skills directly inside the **Skills** tab of the JEA UI (`J`).

---

## 9. Local MCP Server & External AI Agents

JEA includes a built-in **Local MCP Server** (`http://127.0.0.1:25580/mcp`) that lets external AI tools (such as **Claude Desktop**, **Cursor**, **Antigravity**, **GrokBot**, or custom MCP clients) inspect your live Minecraft world and chat with you in-game.

### Starting the Local MCP Server
- **In-Game UI:** Open **`J` → Settings** and toggle **Local MCP Server: ON**.
- **Command:** Run `/jeac mcp start` (and `/jeac mcp stop` or `/jeac mcp status`).

### Connecting an MCP Client
Point your MCP client to the HTTP endpoint:

```json
{
  "mcpServers": {
    "just-enough-agents": {
      "url": "http://127.0.0.1:25580/mcp"
    }
  }
}
```

If you set a **Server Auth Token** in JEA Settings, pass it as an `Authorization: Bearer <token>` header.

### Chatting With Your Connected MCP Agent In-Game
1. Switch JEA's provider to **`MCP Agent`** (model: `bridge`), **or** type `@bot <message>` / `@jea <message>` in normal Minecraft chat.
2. Have your external agent run the `minecraft_companion_loop` prompt (or call `get_player_messages` → Minecraft tools → `reply_to_player`).

---

## 10. Keybinds & Commands Reference

### Default Keybinds
| Key | Action |
| :--- | :--- |
| **`J`** | Open JEA Main UI (Chat, Graph, Actions, Settings, Skills) |
| **`K`** | Quick Ask AI about the looked-at block/entity, or hovered JEI/EMI/Inventory item |
| **`C`** | Calculate Crafting Tree for the looked-at block/entity or hovered item (subtracting storage) |
| **`H`** | Toggle Floating Sight HUD |

### Client Commands (`/jeac` — works even on vanilla/unmodded multiplayer servers)
- `/jeac gui` — Open the JEA main screen
- `/jeac ask <prompt>` — Ask the AI a question
- `/jeac look [prompt]` — Ask about the block/entity under your crosshair
- `/jeac craft <item_id> [count]` — Solve a live crafting tree
- `/jeac script mcfunction <prompt>` — Generate a safe `.mcfunction` proposal
- `/jeac script lua <prompt>` — Generate a ComputerCraft (CC: Tweaked) Lua script proposal
- `/jeac pending` / `/jeac approve <id>` / `/jeac reject <id>` — Review and execute staged actions
- `/jeac provider [preset] [model]` — View or switch active LLM provider/model
- `/jeac mcp start|stop|status` — Control the built-in Local MCP Server

### Server Commands (`/jea` — works on dedicated/integrated servers & console)
- `/jea ask <prompt>` — Ask the server-side AI agent
- `/jea look [prompt]` — Inspect looked-at target server-side
- `/jea craft <item_id> [count]` — Calculate crafting tree server-side
- `/jea storage [filter]` — Inspect nearby containers and modded storage (AE2, Refined Storage, Mekanism QIO, Occultism)
- `/jea script mcfunction <prompt>` / `/jea script lua <prompt>` — Propose scripts
- `/jea pending` / `/jea approve <id>` / `/jea reject <id>` — Manage staged server actions
- `/jea provider [preset] [model]` — View or change server LLM provider (requires OP)
