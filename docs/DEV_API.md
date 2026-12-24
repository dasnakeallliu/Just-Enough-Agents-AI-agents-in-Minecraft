# Just Enough Agents (JEA) — Developer & Addon API Reference

**Package:** `com.justenoughagents.api`  
**API Version:** `1.0.0`

Just Enough Agents provides a clean, exception-isolated Java API for third-party Minecraft mods and modpack addons, plus a localhost **Model Context Protocol (MCP) JSON-RPC 2.0** server for external AI agents and scripts.

---

## Table of Contents

1. [Supported Versions & Event Bus Matrix](#1-supported-versions--event-bus-matrix)
2. [Core Extension Points](#2-core-extension-points)
3. [Event-Based Registration (`JeaRegisterEvent`)](#3-event-based-registration-jearegisterevent)
4. [Direct Static Registration (`JeaApi`)](#4-direct-static-registration-jeaapi)
5. [Pushing Interactive Visual Graphs](#5-pushing-interactive-visual-graphs)
6. [API Reference](#6-api-reference)
7. [Fair-Play & Safety Guidelines](#7-fair-play--safety-guidelines)
8. [Local MCP Server HTTP / JSON-RPC API](#8-local-mcp-server-http--json-rpc-api)

---

## 1. Supported Versions & Event Bus Matrix

| Minecraft Version | Loader | Java | Event Bus | Context Provider Interface |
| :--- | :--- | :--- | :--- | :--- |
| **1.12.2** | Forge `14.23.5.2860` | Java 8 | `MinecraftForge.EVENT_BUS` | `JeaApi.ContextProvider` |
| **1.16.5 (legacy / feature-frozen)** | Forge `36.2.42` | Java 8 | `MinecraftForge.EVENT_BUS` | `JeaContextProvider` |
| **1.20.1** | Forge `47.3.22` | Java 17 | `MinecraftForge.EVENT_BUS` | `JeaContextProvider` |
| **1.21.1** | NeoForge `21.1.77` | Java 21 | `NeoForge.EVENT_BUS` | `JeaContextProvider` |
| **26.1.2** | NeoForge `26.1.2.130` | Java 21 | `NeoForge.EVENT_BUS` | `JeaContextProvider` |
| **26.4** | NeoForge `26.4.0.34-beta` | Java 21 | `NeoForge.EVENT_BUS` | `JeaContextProvider` |

---

## 2. Core Extension Points

Third-party mods can extend JEA in **four** ways:

1. **Custom AI Agent Tools (`JeaAddonTool`)** — Automatically exposed to **all** in-game LLM providers (OpenAI, Gemini, Anthropic, DeepSeek, Grok, Kimi, Ollama) *and* to the built-in Local MCP server (`tools/list` & `tools/call`).
2. **Custom Storage Adapters (`JeaStorageAdapter`)** — Automatically queried by JEA's `CraftingTreeSolver` and `check_storage` tool to subtract items stored in your mod's custom vaults, networks, or backpacks.
3. **Dynamic System Prompt Context Providers (`JeaContextProvider`)** — Inject mod-specific tips, progression rules, or live machine/pack state into the AI agent's system prompt.
4. **Interactive Visual Graphs (`JeaApi.pushVisualGraph(...)`)** — Push pan/zoom node graphs directly into JEA's **Graph** tab and Corner Mini-Graph HUD.

---

## 3. Event-Based Registration (`JeaRegisterEvent`)

`JeaRegisterEvent` is fired during `FMLCommonSetupEvent` (or `FMLInitializationEvent` on 1.12.2).

### NeoForge (`1.21.1`, `26.1.2`, `26.4`)

```java
package com.example.myjeaaddon;

import com.google.gson.JsonObject;
import com.justenoughagents.api.*;
import net.minecraft.world.entity.player.Player;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;

import java.util.List;
import java.util.Map;

@EventBusSubscriber(modid = "myjeaaddon")
public final class MyJeaIntegration {

    @SubscribeEvent
    public static void onJeaRegister(JeaRegisterEvent event) {
        // 1. Register a custom AI tool
        event.registerTool(new JeaAddonTool() {
            @Override
            public String name() {
                return "myaddon_inspect_power";
            }

            @Override
            public String description() {
                return "Inspects the player's nearby MyAddon RF power network and returns stored/max energy.";
            }

            @Override
            public List<JeaToolParameter> parameters() {
                return List.of(
                        new JeaToolParameter("radius", "integer", "Search radius in blocks (default 16)", false)
                );
            }

            @Override
            public String execute(JsonObject args, JeaToolContext ctx) {
                if (ctx.fairPlayRestricted()) {
                    // Respect Survival/non-OP line-of-sight rules if scanning hidden blocks!
                }
                int radius = args.has("radius") ? args.get("radius").getAsInt() : 16;
                return "Power network within " + radius + " blocks: 120,000 / 500,000 RF (OK)";
            }
        });

        // 2. Register a custom storage adapter for JEA's crafting tree solver
        event.registerStorageAdapter(new JeaStorageAdapter() {
            @Override
            public String getSourceName() {
                return "MyAddon Vault";
            }

            @Override
            public Map<String, Long> queryItems(Player player, int scanRadius) {
                return Map.of("minecraft:iron_ingot", 256L);
            }
        });

        // 3. Register a dynamic system prompt context provider
        event.registerContextProvider("myaddon", gameDir ->
                "In MyAddon, players must craft a Kinetic Core before unlocking Tier 2 machines."
        );
    }
}
```

### Forge (`1.20.1` & `1.16.5`)

Use `@Mod.EventBusSubscriber(modid = "myjeaaddon", bus = Mod.EventBusSubscriber.Bus.FORGE)` and `net.minecraftforge.eventbus.api.SubscribeEvent`:

```java
@Mod.EventBusSubscriber(modid = "myjeaaddon", bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class MyJeaIntegration {
    @SubscribeEvent
    public static void onJeaRegister(JeaRegisterEvent event) {
        // Identical event.registerTool / registerStorageAdapter / registerContextProvider calls
    }
}
```

### Forge (`1.12.2`)

Use `@Mod.EventBusSubscriber(modid = "myjeaaddon")` with `net.minecraftforge.fml.common.eventhandler.SubscribeEvent`, Java 8 syntax (`Collections.singletonList(...)`), and `JeaApi.ContextProvider`.

---

## 4. Direct Static Registration (`JeaApi`)

If you prefer soft-dependency loading without subscribing to `JeaRegisterEvent`, guard your call with `ModList.get().isLoaded("justenoughagents")` (or `Loader.isModLoaded("justenoughagents")` on 1.12.2) inside common setup:

```java
if (ModList.get().isLoaded("justenoughagents")) {
    JeaApi.registerTool(myTool);
    JeaApi.registerStorageAdapter(myStorageAdapter);
    JeaApi.registerContextProvider("myaddon", myContextProvider);
}
```

You can also unregister dynamically at runtime:

```java
JeaApi.unregisterTool("myaddon_inspect_power");
JeaApi.unregisterContextProvider("myaddon");
```

---

## 5. Pushing Interactive Visual Graphs

Any mod can push a structured node-and-edge graph straight into JEA's interactive **Graph** tab (and the optional bottom-right Mini-Graph HUD):

```java
boolean added = JeaApi.pushVisualGraph(
    "MyAddon Tech Tree",
    "["
        + "{\"id\":\"n1\",\"label\":\"Iron Ingot\",\"subtitle\":\"Raw\",\"category\":\"resource\"},"
        + "{\"id\":\"n2\",\"label\":\"Kinetic Core\",\"subtitle\":\"Tier 1\",\"category\":\"machine\"},"
        + "{\"id\":\"n3\",\"label\":\"Fusion Matrix\",\"subtitle\":\"Endgame\",\"category\":\"goal\"}"
        + "]",
    "["
        + "{\"from\":\"n1\",\"to\":\"n2\",\"label\":\"press\"},"
        + "{\"from\":\"n2\",\"to\":\"n3\",\"label\":\"assemble\"}"
        + "]"
);
```

Supported node `category` values for color-coding:
- `goal` — Final target node
- `step` — Intermediate crafting/progression step
- `machine` — Machine or multiblock requirement
- `resource` — Base raw resource
- `done` — Completed / already in storage
- `warning` — Caution / special requirement
- `missing` — Missing ingredient or blocker

---

## 6. API Reference

### `JeaAddonTool`
| Method | Return Type | Description |
| :--- | :--- | :--- |
| `name()` | `String` | Unique snake_case tool identifier (e.g. `myaddon_inspect_power`). |
| `description()` | `String` | Clear natural-language description shown to the LLM / MCP client. |
| `parameters()` | `List<JeaToolParameter>` | Schema parameters `(name, type, description, required)`. Types: `"string"`, `"integer"`, `"number"`, `"boolean"`. |
| `execute(JsonObject args, JeaToolContext ctx)` | `String` | Executes the tool and returns a concise text or JSON result for the LLM. |

### `JeaToolContext`
| Field / Accessor | Type | Description |
| :--- | :--- | :--- |
| `player()` | `Player` | Current player (nullable when invoked from console/tests). |
| `recipeManager()` | `RecipeManager` | Live world recipe manager (nullable). |
| `registryAccess()` | `RegistryAccess` | Live registry access (nullable). |
| `gameDir()` | `Path` | Minecraft instance root directory. |
| `fairPlayRestricted()` | `boolean` | `true` when the player is in Survival/Adventure without OP, or when `enforceStrictFairPlay` is enabled in modpack config. |

### `JeaStorageAdapter`
| Method | Return Type | Description |
| :--- | :--- | :--- |
| `getSourceName()` | `String` | Human-readable label shown in `check_storage` and crafting tree summaries. |
| `queryItems(Player player, int scanRadius)` | `Map<String, Long>` | Returns item registry IDs (e.g. `"minecraft:iron_ingot"`) mapped to available counts. |

### `JeaContextProvider`
| Method | Return Type | Description |
| :--- | :--- | :--- |
| `provideContext(Path gameDir)` | `String` | Returns concise prompt context injected under `=== Addon Context ===`. |

---

## 7. Fair-Play & Safety Guidelines

- **Respect `ctx.fairPlayRestricted()`**: Whenever your tool scans blocks, ores, containers, or entities in the world, check `ctx.fairPlayRestricted()`. When `true`, restrict results to direct line-of-sight or already-visible targets so your addon does not act as an X-Ray or ESP cheat on Survival servers.
- **Exception Isolation**: Exceptions thrown by addon tools, storage adapters, or context providers are automatically caught and isolated by JEA so they will never crash Minecraft or break other tools.
- **Keep Tool Output Concise**: Return structured, compact text (ideally < 2,000 characters) so it fits cleanly inside LLM context windows.

---

## 8. Local MCP Server HTTP / JSON-RPC API

JEA includes a built-in **localhost-only** (`127.0.0.1`) MCP server (default port `25580`) implementing **MCP Protocol `2024-11-05`** over JSON-RPC 2.0 HTTP.

### Endpoints

| Method | Path | Description |
| :--- | :--- | :--- |
| `GET` | `http://127.0.0.1:25580/health` | Returns server status (`{"status":"ok",...}`). |
| `POST` | `http://127.0.0.1:25580/mcp` | JSON-RPC 2.0 MCP endpoint (`initialize`, `tools/list`, `tools/call`, `prompts/list`, `prompts/get`). |

### Authentication

If a Bearer token is configured in JEA Settings (stored in `<gameDir>/jeaApi_PRIVITE_DO_NOT_SHARE` as `mcp_server_auth_token`), include:

```http
Authorization: Bearer <your-token>
```

### Connected MCP Bridge Tools

In addition to all built-in Minecraft inspection tools and registered `JeaAddonTool`s, the MCP server exposes two companion-bridge tools for two-way in-game chat:

- `get_player_messages({"wait_seconds": 20})` — Long-polls for messages typed by the player in the JEA Chat GUI (when provider is set to `MCP Agent`) or via `@bot <msg>` / `@jea <msg>` in Minecraft chat.
- `reply_to_player({"message": "..."})` — Sends your agent's reply directly back to the player's JEA Chat and Sight HUD.

It also exposes the starter prompt `minecraft_companion_loop` via `prompts/get` to bootstrap external MCP clients as live in-game companions.
