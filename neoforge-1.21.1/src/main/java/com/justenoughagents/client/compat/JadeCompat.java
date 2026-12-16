package com.justenoughagents.client.compat;

import com.justenoughagents.JustEnoughAgents;
import com.justenoughagents.config.JeaClientConfig;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.fml.ModList;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * Zero-hard-dependency integration with Jade & all Jade Addons (Create, GregTech, Mekanism, AE2, etc.).
 *
 * When Jade is installed:
 * 1. Registers a JadeTooltipCollectedCallback via dynamic Proxy on WailaClientRegistration.INSTANCE
 *    at high priority (10000) so it runs AFTER Jade and every Jade Addon have populated the tooltip.
 * 2. Captures the live Jade + Jade Addons tooltip text (energy, fluid, stress/RPM, EU/t, crop growth,
 *    beehive stats, machine progress, etc.) and feeds it into TargetInspector for the AI Agent.
 * 3. Appends JEA's localized hotkey hint ([K] Ask AI  [C] Craft  [J] UI) directly into Jade's tooltip
 *    so SightHudOverlay can hide its duplicate target card without losing functionality.
 */
public final class JadeCompat {
    private static final ResourceLocation JEA_HINT_TAG = ResourceLocation.fromNamespaceAndPath(JustEnoughAgents.MOD_ID, "hud_hint");
    private static final long CONTEXT_TTL_MS = 2500L;

    private static volatile boolean jadeLoaded = false;
    private static volatile boolean callbackRegistered = false;
    private static volatile String lastJadeTooltipText = "";
    private static volatile long lastJadeUpdateMs = 0L;

    private JadeCompat() {
    }

    public static void init() {
        try {
            jadeLoaded = ModList.get() != null && ModList.get().isLoaded("jade");
            if (!jadeLoaded) {
                return;
            }

            Class<?> regClass = Class.forName("snownee.jade.impl.WailaClientRegistration");
            Field instField = regClass.getField("INSTANCE");
            Object registration = instField.get(null);

            Class<?> callbackInterface = Class.forName("snownee.jade.api.callback.JadeTooltipCollectedCallback");
            Method addCallback = registration.getClass().getMethod("addTooltipCollectedCallback", int.class, callbackInterface);

            Object proxy = Proxy.newProxyInstance(
                    callbackInterface.getClassLoader(),
                    new Class<?>[]{callbackInterface},
                    (p, method, args) -> {
                        if ("onTooltipCollected".equals(method.getName()) && args != null && args.length >= 2) {
                            onJadeTooltipCollected(args[0], args[1]);
                        }
                        return null;
                    }
            );

            // Priority 10000 runs after Jade & Jade Addons finish adding their components
            addCallback.invoke(registration, 10000, proxy);
            callbackRegistered = true;
            JustEnoughAgents.LOGGER.info("Just Enough Agents: Jade & Jade Addons HUD integration enabled.");
        } catch (Throwable t) {
            callbackRegistered = false;
            JustEnoughAgents.LOGGER.warn("Just Enough Agents: Jade detected but reflection hook failed ({}); falling back to standalone Sight HUD.",
                    t.getClass().getSimpleName());
        }
    }

    private static void onJadeTooltipCollected(Object tooltipObj, Object accessorObj) {
        if (tooltipObj == null) {
            return;
        }
        try {
            // 1. Capture live Jade + Jade Addons tooltip text BEFORE appending JEA's own hint line
            Method getMessage = tooltipObj.getClass().getMethod("getMessage");
            Object rawMsg = getMessage.invoke(tooltipObj);
            if (rawMsg instanceof String text && !text.isBlank()) {
                lastJadeTooltipText = text.trim();
                lastJadeUpdateMs = System.currentTimeMillis();
            }

            // 2. Append JEA's localized hotkey hint inside Jade's native tooltip
            if (JeaClientConfig.HUD_ENABLED.get() && JeaClientConfig.HUD_JADE_INTEGRATION.get()) {
                Component hint = Component.translatable("jea.hud.hint").withStyle(ChatFormatting.AQUA);
                Method addTagged = tooltipObj.getClass().getMethod("add", Component.class, ResourceLocation.class);
                addTagged.invoke(tooltipObj, hint, JEA_HINT_TAG);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Returns true when Jade is installed, our callback is active, and Jade HUD integration is enabled.
     * In this mode, SightHudOverlay hides its duplicate Target Info Card because Jade is already
     * rendering the target + Jade Addons + JEA's hotkey hint.
     */
    public static boolean isJadeHudActive() {
        try {
            return jadeLoaded && callbackRegistered && JeaClientConfig.HUD_JADE_INTEGRATION.get();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Returns the most recent Jade + Jade Addons tooltip text if captured within the last 2.5 seconds.
     */
    public static String getRecentJadeContext() {
        if (!jadeLoaded || !callbackRegistered) {
            return "";
        }
        if ((System.currentTimeMillis() - lastJadeUpdateMs) > CONTEXT_TTL_MS) {
            return "";
        }
        String txt = lastJadeTooltipText;
        if (txt == null || txt.isBlank()) {
            return "";
        }
        return txt.length() > 1200 ? txt.substring(0, 1200) + "..." : txt;
    }
}
