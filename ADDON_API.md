# Just Enough Agents (JEA) Addon Developer API

> **See also:** [Full Cross-Version Developer API Reference (Forge 1.12.2–1.20.1 & NeoForge 1.21.1–26.4 + Local MCP API)](docs/DEV_API.md) · [Configuration & Setup Tutorial](docs/CONFIGURATION.md)

**API Package:** `com.justenoughagents.api`  
**API Version:** `1.0.0` (Minecraft `1.20.1` Forge)

Third-party Forge mods and modpack addons can extend Just Enough Agents in four ways:
1. **Custom AI Agent Tools** (`JeaAddonTool`) — automatically exposed to all in-game LLM providers *and* the built-in Local MCP server.
2. **Custom Storage Adapters** (`JeaStorageAdapter`) — automatically queried by JEA's crafting tree solver to subtract stored items.
3. **Dynamic System Prompt Context Providers** (`JeaContextProvider`) — inject mod-specific tips, mechanics, or live progression state into the agent prompt.
4. **Visual Graphs** (`JeaApi.pushVisualGraph(...)`) — push interactive pan/zoom node graphs directly into JEA's Graph tab.

---

## 1. Listening to `JeaRegisterEvent` (Recommended)

`JeaRegisterEvent` is posted on `MinecraftForge.EVENT_BUS` during `FMLCommonSetupEvent`.

```java
package com.example.myjeaaddon;

import com.google.gson.JsonObject;
import com.justenoughagents.api.*;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.List;
import java.util.Map;

@Mod.EventBusSubscriber(modid = "myjeaaddon", bus = Mod.EventBusSubscriber.Bus.FORGE)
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

---

## 2. Direct Static Registration (Optional)

You can also register directly at any time (for example inside `FMLCommonSetupEvent`, guarded by `ModList.get().isLoaded("justenoughagents")`):

```java
JeaApi.registerTool(myTool);
JeaApi.registerStorageAdapter(myStorageAdapter);
JeaApi.registerContextProvider("myaddon", myContextProvider);
```

And to push an interactive flowchart/graph straight into the JEA **Graph** tab:

```java
JeaApi.pushVisualGraph(
    "MyAddon Tech Tree",
    "[{\"id\":\"n1\",\"label\":\"Iron Ingot\",\"subtitle\":\"Raw\",\"category\":\"resource\"}," +
    " {\"id\":\"n2\",\"label\":\"Kinetic Core\",\"subtitle\":\"Tier 1\",\"category\":\"goal\"}]",
    "[{\"from\":\"n1\",\"to\":\"n2\",\"label\":\"press\"}]"
);
```

---

## 3. Fair-Play & Safety Guidelines

- Check `ctx.fairPlayRestricted()` inside any world/entity scanning tool — it is `true` when the player is in Survival/Adventure mode without OP/cheats, so addons should avoid leaking hidden ores, chests, or unseen mobs/players.
- Exceptions thrown by addon tools, storage adapters, or context providers are automatically isolated by JEA so they will never crash the game or break other tools.
