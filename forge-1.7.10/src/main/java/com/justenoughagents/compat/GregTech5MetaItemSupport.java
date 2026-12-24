package com.justenoughagents.compat;

import com.justenoughagents.crafting.RecipeData;
import cpw.mods.fml.common.registry.GameData;
import cpw.mods.fml.common.registry.GameRegistry;
import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.oredict.OreDictionary;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Reflection-safe, NBT-first support for Minecraft 1.7.10 GregTech 5 / GT5u / GTNH
 * and GregTech addon MetaItems, MetaTools, MetaTileEntities, Ore TileEntities,
 * and canonical metadata+NBT item keys ({@code modid:name@meta{k=v,...}}) in pure Java 8.
 */
public final class GregTech5MetaItemSupport {
    private static final int MAX_NBT_IDENTITY_KEYS = 8;

    private static final Set<String> GT_ADDON_MOD_IDS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "gregtech", "gregtech_nh", "gregtechmod", "gt5u", "gtnewhorizons",
            "bartworks", "miscutils", "gtplusplus", "goodgenerator", "tectech",
            "kubatech", "gtnhintergalactic", "kekztech", "detravscannermod",
            "galacticgreg", "gtnhlanth", "dreamcraft", "boxplus",
            "gtnhtranslation", "newhorizonscoremod", "gtnhcoremod"
    )));

    private static final String[] GT_PACKAGE_PREFIXES = new String[] {
            "gregtech.", "gtPlusPlus.", "com.github.bartimaeusnek.",
            "goodgenerator.", "com.github.technus.", "kubatech.", "kekztech.",
            "gtnhlanth.", "com.gtnewhorizon.gtnhintergalactic.",
            "com.gtnewhorizons.", "com.detrav.", "galacticgreg.", "bloodasp."
    };

    private static final Set<String> VOLATILE_NBT_KEYS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "damage", "maxdamage", "charge", "maxcharge", "energy", "menergy",
            "repaircost", "ench", "gt.toolstats.damage", "gt.toolstats.maxdamage",
            "gt.toolstats.lastdamage", "fluid.amount", "amount",
            "gt.toolstats.harvestlevel", "gt.toolstats.attackdamage", "gt.toolstats.miningspeed",
            "display.lore", "attributeModifiers".toLowerCase(Locale.ROOT)
    )));

    private static final String[] PRIORITY_IDENTITY_NBT_KEYS = new String[] {
            "Configuration", "circuit", "CircuitConfig", "mID", "MetaTileEntity",
            "FluidName", "Fluid.FluidName", "aFluid", "mFluid",
            "GT.ToolStats.PrimaryMaterial", "GT.ToolStats.SecondaryMaterial",
            "GT.PartStats.Material", "GT.PartStats.PrimaryMaterial", "GT.PartStats.SecondaryMaterial",
            "werkstoff", "Material", "Mode", "mMode", "Research", "BioCulture", "FuelType",
            "display.Name"
    };

    public static final class ParsedItemKey {
        private final String registryName;
        private final int meta;
        private final boolean hasExplicitMeta;
        private final boolean wildcard;
        private final String nbtSuffix;

        public ParsedItemKey(String registryName, int meta, boolean hasExplicitMeta) {
            this(registryName, meta, hasExplicitMeta, meta == OreDictionary.WILDCARD_VALUE || meta < 0, "");
        }

        public ParsedItemKey(String registryName, int meta, boolean hasExplicitMeta, boolean wildcard, String nbtSuffix) {
            this.registryName = registryName == null ? "" : registryName;
            this.meta = wildcard ? OreDictionary.WILDCARD_VALUE : Math.max(0, meta);
            this.hasExplicitMeta = hasExplicitMeta;
            this.wildcard = wildcard;
            this.nbtSuffix = nbtSuffix == null ? "" : nbtSuffix;
        }

        public String registryName() { return registryName; }
        public int meta() { return meta; }
        public boolean hasExplicitMeta() { return hasExplicitMeta; }
        public boolean isWildcard() { return wildcard; }
        public String nbtSuffix() { return nbtSuffix; }
        public boolean hasNbt() { return !nbtSuffix.isEmpty(); }

        public String canonicalKey() {
            if (registryName.isEmpty()) return "";
            if (wildcard) return registryName + "@*" + nbtSuffix;
            if (hasExplicitMeta) return registryName + "@" + meta + nbtSuffix;
            return registryName + nbtSuffix;
        }
    }

    public static final class MetaTileEntityInfo {
        private final String metaTileId;
        private final String displayName;
        private final ItemStack iconStack;
        private final Boolean structureFormed;
        private final String extraSummary;

        public MetaTileEntityInfo(String metaTileId, String displayName, ItemStack iconStack,
                                  Boolean structureFormed, String extraSummary) {
            this.metaTileId = metaTileId;
            this.displayName = displayName;
            this.iconStack = iconStack;
            this.structureFormed = structureFormed;
            this.extraSummary = extraSummary == null ? "" : extraSummary;
        }

        public String metaTileId() { return metaTileId; }
        public String displayName() { return displayName; }
        public ItemStack iconStack() { return iconStack; }
        public Boolean structureFormed() { return structureFormed; }
        public String extraSummary() { return extraSummary; }
    }

    public static final class GtOreTileInfo {
        private final int oreMeta;
        private final String itemKey;
        private final String displayName;
        private final ItemStack iconStack;
        private final List<String> oreDictTags;
        private final String extraSummary;

        public GtOreTileInfo(int oreMeta, String itemKey, String displayName, ItemStack iconStack,
                             List<String> oreDictTags, String extraSummary) {
            this.oreMeta = oreMeta;
            this.itemKey = itemKey;
            this.displayName = displayName;
            this.iconStack = iconStack;
            this.oreDictTags = oreDictTags;
            this.extraSummary = extraSummary;
        }

        public int oreMeta() { return oreMeta; }
        public String itemKey() { return itemKey; }
        public String displayName() { return displayName; }
        public ItemStack iconStack() { return iconStack; }
        public List<String> oreDictTags() { return oreDictTags; }
        public String extraSummary() { return extraSummary; }
    }

    private GregTech5MetaItemSupport() {
    }

    public static boolean isEmpty(ItemStack stack) {
        return stack == null || stack.getItem() == null || stack.stackSize <= 0;
    }

    public static String registryNameOf(Item item) {
        if (item == null) return "";
        try {
            String name = GameData.getItemRegistry().getNameForObject(item);
            if (name != null && !name.isEmpty()) return name;
        } catch (Throwable ignored) {
        }
        try {
            GameRegistry.UniqueIdentifier uid = GameRegistry.findUniqueIdentifierFor(item);
            if (uid != null) return uid.modId + ":" + uid.name;
        } catch (Throwable ignored) {
        }
        return "";
    }

    public static String registryNameOf(Block block) {
        if (block == null) return "";
        try {
            String name = GameData.getBlockRegistry().getNameForObject(block);
            if (name != null && !name.isEmpty()) return name;
        } catch (Throwable ignored) {
        }
        try {
            GameRegistry.UniqueIdentifier uid = GameRegistry.findUniqueIdentifierFor(block);
            if (uid != null) return uid.modId + ":" + uid.name;
        } catch (Throwable ignored) {
        }
        return "";
    }

    public static String modIdOf(String registryName) {
        if (registryName == null) return "minecraft";
        int colon = registryName.indexOf(':');
        return colon > 0 ? registryName.substring(0, colon) : "minecraft";
    }

    /**
     * Pure Java 8 check: returns true if a mod ID or item key belongs to GregTech 5 / GT5u / GTNH
     * or a known GregTech addon (BartWorks, GT++/miscutils, GoodGenerator, TecTech, KubaTech,
     * GTNHIntergalactic, KekzTech, DetravScannerMod, GalacticGreg, GTNHLanth, DreamCraft, etc.).
     */
    public static boolean isGregTechOrAddonKey(String rawKey) {
        if (rawKey == null || rawKey.trim().isEmpty()) return false;
        String lower = rawKey.trim().toLowerCase(Locale.ROOT);
        int brace = lower.indexOf('{');
        if (brace >= 0) lower = lower.substring(0, brace);
        int at = lower.indexOf('@');
        if (at >= 0) lower = lower.substring(0, at);
        String modId = modIdOf(lower);
        if (GT_ADDON_MOD_IDS.contains(modId)) return true;
        return lower.contains("gt.metaitem") || lower.contains("gt.metatool")
                || lower.contains("gt.blockmachines") || lower.contains("gt.blockores")
                || lower.contains("gt.blockcasings") || lower.contains("gt.integrated_circuit")
                || lower.contains("gt.bwmeta") || lower.contains("bw.blockores")
                || lower.contains("bw.werkstoff") || lower.contains("bw.metaitem")
                || lower.contains("metaitem");
    }

    public static boolean isGregTechMetaItem(ItemStack stack) {
        if (isEmpty(stack)) return false;
        Item item = stack.getItem();
        String cls = item.getClass().getName();
        for (String prefix : GT_PACKAGE_PREFIXES) {
            if (cls.startsWith(prefix)) return true;
        }
        String reg = registryNameOf(item);
        return isGregTechOrAddonKey(reg);
    }

    /**
     * Canonical metadata+NBT item key for 1.7.10:
     * - For GregTech & GT-addon stacks: ALWAYS reads from {@code stack.writeToNBT(new NBTTagCompound())}
     *   ({@code id}, {@code Damage}, and identity-bearing {@code tag} sub-NBT), NEVER bare registry name alone.
     *   Concrete items emit {@code modid:name@meta} (even when meta == 0) plus deterministic {@code {k=v,...}} when
     *   identity NBT is present. Wildcard damage ({@code 32767} / negative) emits {@code @*} (+ NBT if present)
     *   so wildcards never collapse distinct concrete GT items.
     * - For non-GT items: {@code modid:name@meta} for subtypes / non-damageable meta > 0, else {@code modid:name}.
     */
    public static String itemKey(ItemStack stack) {
        if (isEmpty(stack)) return "";
        if (isGregTechMetaItem(stack)) {
            return extractGregTechKeyFromStackNbt(stack);
        }
        Item item = stack.getItem();
        String reg = registryNameOf(item);
        if (reg.isEmpty()) return "";
        int meta = stack.getItemDamage();
        if (meta == OreDictionary.WILDCARD_VALUE || meta < 0) {
            return reg;
        }
        boolean useMeta = item.getHasSubtypes() || (meta > 0 && !item.isDamageable());
        return useMeta ? (reg + "@" + meta) : reg;
    }

    private static String extractGregTechKeyFromStackNbt(ItemStack stack) {
        String reg = "";
        int rawDamage = stack.getItemDamage();
        NBTTagCompound tag = null;
        try {
            NBTTagCompound stackNbt = new NBTTagCompound();
            stack.writeToNBT(stackNbt);
            if (stackNbt.hasKey("id")) {
                int numericId = stackNbt.getShort("id") & 0xFFFF;
                Item nbtItem = Item.getItemById(numericId);
                if (nbtItem != null) {
                    reg = registryNameOf(nbtItem);
                }
            }
            if (stackNbt.hasKey("Damage")) {
                rawDamage = stackNbt.getShort("Damage");
            }
            if (stackNbt.hasKey("tag", 10)) {
                tag = stackNbt.getCompoundTag("tag");
            }
        } catch (Throwable ignored) {
        }
        if (reg.isEmpty()) {
            reg = registryNameOf(stack.getItem());
        }
        if (reg.isEmpty()) return "";
        if (tag == null && stack.hasTagCompound()) {
            tag = stack.getTagCompound();
        }
        boolean isWildcard = (rawDamage == OreDictionary.WILDCARD_VALUE || rawDamage < 0);
        int meta = isWildcard ? OreDictionary.WILDCARD_VALUE : (rawDamage & 0xFFFF);
        Map<String, String> flatNbt = new LinkedHashMap<String, String>();
        if (tag != null) {
            flattenNbtCompound(tag, "", 0, flatNbt);
        }
        Map<String, String> identity = filterGtIdentityNbt(flatNbt);
        return formatItemKey(reg, meta, isWildcard, identity);
    }

    @SuppressWarnings("unchecked")
    private static void flattenNbtCompound(NBTTagCompound compound, String prefix, int depth, Map<String, String> out) {
        if (compound == null || depth > 2 || out.size() >= 32) return;
        try {
            Set<?> keys = compound.func_150296_c();
            if (keys == null) return;
            List<String> sortedKeys = new ArrayList<String>();
            for (Object ko : keys) {
                if (ko != null) sortedKeys.add(ko.toString());
            }
            Collections.sort(sortedKeys);
            for (String k : sortedKeys) {
                if (out.size() >= 32) break;
                String fullKey = prefix.isEmpty() ? k : (prefix + "." + k);
                byte type = compound.func_150299_b(k);
                if (type == 10) {
                    flattenNbtCompound(compound.getCompoundTag(k), fullKey, depth + 1, out);
                } else if (type == 8) {
                    String val = compound.getString(k);
                    if (val != null && !val.isEmpty()) out.put(fullKey, stripMcColors(val));
                } else if (type == 1) {
                    out.put(fullKey, String.valueOf(compound.getByte(k)));
                } else if (type == 2) {
                    out.put(fullKey, String.valueOf(compound.getShort(k)));
                } else if (type == 3) {
                    out.put(fullKey, String.valueOf(compound.getInteger(k)));
                } else if (type == 4) {
                    out.put(fullKey, String.valueOf(compound.getLong(k)));
                } else if (type == 5) {
                    out.put(fullKey, String.valueOf(compound.getFloat(k)));
                } else if (type == 6) {
                    out.put(fullKey, String.valueOf(compound.getDouble(k)));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Filters flattened NBT dot-keys down to deterministic, identity-bearing GregTech/addon fields,
     * excluding volatile durability, charge/energy, enchantment, and fluid-amount tags.
     */
    public static Map<String, String> filterGtIdentityNbt(Map<String, String> flattenedNbt) {
        if (flattenedNbt == null || flattenedNbt.isEmpty()) return Collections.emptyMap();
        TreeMap<String, String> selected = new TreeMap<String, String>();
        // 1. Prioritize well-known GT5 / GTNH identity keys first
        for (String pk : PRIORITY_IDENTITY_NBT_KEYS) {
            if (selected.size() >= MAX_NBT_IDENTITY_KEYS) break;
            for (Map.Entry<String, String> e : flattenedNbt.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                if (e.getKey().equalsIgnoreCase(pk)) {
                    String v = sanitizeNbtVal(e.getValue());
                    if (!v.isEmpty()) selected.put(pk, v);
                    break;
                }
            }
        }
        // 2. Fill remaining slots with non-volatile scalar/string tags (covers GT-addon custom NBT even when a priority key like display.Name or mID is also present)
        if (selected.size() < MAX_NBT_IDENTITY_KEYS) {
            Set<String> selectedLower = new HashSet<String>();
            for (String sk : selected.keySet()) {
                selectedLower.add(sk.toLowerCase(Locale.ROOT));
            }
            TreeMap<String, String> sorted = new TreeMap<String, String>();
            for (Map.Entry<String, String> e : flattenedNbt.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                String k = e.getKey().trim();
                String kl = k.toLowerCase(Locale.ROOT);
                if (k.isEmpty() || selectedLower.contains(kl)
                        || VOLATILE_NBT_KEYS.contains(kl)
                        || kl.endsWith(".damage") || kl.endsWith(".maxdamage") || kl.endsWith(".lastdamage")
                        || kl.endsWith(".totaldamage") || kl.endsWith(".charge") || kl.endsWith(".maxcharge")
                        || kl.endsWith(".energy") || kl.endsWith(".menergy") || kl.endsWith(".amount")
                        || kl.endsWith(".repaircost") || kl.startsWith("ench.") || kl.startsWith("display.lore")
                        || kl.startsWith("attributemodifiers")) {
                    continue;
                }
                String v = sanitizeNbtVal(e.getValue());
                if (!v.isEmpty()) sorted.put(k, v);
            }
            for (Map.Entry<String, String> e : sorted.entrySet()) {
                if (selected.size() >= MAX_NBT_IDENTITY_KEYS) break;
                selected.put(e.getKey(), e.getValue());
            }
        }
        return selected;
    }

    public static String formatCanonicalNbt(Map<String, String> identityNbt) {
        if (identityNbt == null || identityNbt.isEmpty()) return "";
        TreeMap<String, String> sorted = new TreeMap<String, String>();
        for (Map.Entry<String, String> e : identityNbt.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) continue;
            String k = e.getKey().trim();
            String v = sanitizeNbtVal(e.getValue());
            if (!k.isEmpty() && !v.isEmpty()) {
                sorted.put(k, v);
            }
        }
        if (sorted.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> e : sorted.entrySet()) {
            if (!first) sb.append(',');
            sb.append(e.getKey()).append('=').append(e.getValue());
            first = false;
        }
        sb.append('}');
        return sb.toString();
    }

    public static String formatItemKey(String regId, int meta, boolean isWildcard, Map<String, String> identityNbt) {
        if (regId == null || regId.trim().isEmpty()) return "";
        String reg = regId.trim();
        String nbt = formatCanonicalNbt(identityNbt);
        if (isWildcard || meta == OreDictionary.WILDCARD_VALUE || meta < 0) {
            return reg + "@*" + nbt;
        }
        return reg + "@" + meta + nbt;
    }

    /**
     * Strict key match for GregTech / GT-addon items: prevents bare registry IDs,
     * wildcard {@code @*}, different {@code @meta}, or different {@code {nbt}} suffixes
     * from collapsing together.
     */
    public static boolean keysMatchForGt(String expectedKey, String candidateKey) {
        if (expectedKey == null || candidateKey == null) return false;
        if (expectedKey.equals(candidateKey)) return true;
        ParsedItemKey a = parseItemKey(expectedKey);
        ParsedItemKey b = parseItemKey(candidateKey);
        if (!a.registryName().equalsIgnoreCase(b.registryName())) return false;
        if (a.isWildcard() != b.isWildcard()) return false;
        if (!a.isWildcard()) {
            if (a.hasExplicitMeta() != b.hasExplicitMeta()) return false;
            if (a.hasExplicitMeta() && a.meta() != b.meta()) return false;
        }
        return a.nbtSuffix().equals(b.nbtSuffix());
    }

    /**
     * Renders a compact human-readable label for a canonical {@code {k=v,...}} NBT suffix.
     */
    public static String formatShortNbtBadge(String nbtSuffix) {
        if (nbtSuffix == null || nbtSuffix.length() < 3 || nbtSuffix.charAt(0) != '{'
                || nbtSuffix.charAt(nbtSuffix.length() - 1) != '}') {
            return "";
        }
        String inner = nbtSuffix.substring(1, nbtSuffix.length() - 1);
        Map<String, String> map = new LinkedHashMap<String, String>();
        for (String part : inner.split(",")) {
            int eq = part.indexOf('=');
            if (eq > 0 && eq < part.length() - 1) {
                map.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
            }
        }
        if (map.isEmpty()) return "";
        String prim = map.get("GT.ToolStats.PrimaryMaterial");
        String sec = map.get("GT.ToolStats.SecondaryMaterial");
        if (prim != null) {
            return "{" + prim + (sec != null ? "/" + sec : "") + "}";
        }
        List<String> parts = new ArrayList<String>();
        for (Map.Entry<String, String> e : map.entrySet()) {
            String k = e.getKey();
            if ("Configuration".equals(k)) parts.add("cfg=" + e.getValue());
            else if ("FluidName".equals(k) || "Fluid.FluidName".equals(k)) parts.add("fluid=" + e.getValue());
            else if ("display.Name".equals(k)) parts.add("name=" + e.getValue());
            else parts.add(k + "=" + e.getValue());
        }
        return "{" + String.join(", ", parts) + "}";
    }

    public static ParsedItemKey parseItemKey(String rawKey) {
        if (rawKey == null) return new ParsedItemKey("", 0, false, false, "");
        String s = rawKey.trim();
        if (s.isEmpty()) return new ParsedItemKey("", 0, false, false, "");

        String nbtSuffix = "";
        int openBrace = s.indexOf('{');
        if (openBrace >= 0 && s.endsWith("}")) {
            nbtSuffix = s.substring(openBrace).trim();
            s = s.substring(0, openBrace).trim();
        }
        if (s.isEmpty()) return new ParsedItemKey("", 0, false, false, nbtSuffix);

        int at = s.lastIndexOf('@');
        if (at > 0 && at < s.length() - 1) {
            String metaToken = s.substring(at + 1).trim();
            String reg = s.substring(0, at).trim();
            if ("*".equals(metaToken)) {
                return new ParsedItemKey(reg, OreDictionary.WILDCARD_VALUE, true, true, nbtSuffix);
            }
            try {
                int m = Integer.parseInt(metaToken);
                boolean wild = (m == OreDictionary.WILDCARD_VALUE || m < 0);
                return new ParsedItemKey(reg, wild ? OreDictionary.WILDCARD_VALUE : m, true, wild, nbtSuffix);
            } catch (NumberFormatException ignored) {
            }
        }
        int firstColon = s.indexOf(':');
        int lastColon = s.lastIndexOf(':');
        if (firstColon > 0 && lastColon > firstColon && lastColon < s.length() - 1) {
            String metaToken = s.substring(lastColon + 1).trim();
            if ("*".equals(metaToken)) {
                return new ParsedItemKey(s.substring(0, lastColon).trim(), OreDictionary.WILDCARD_VALUE, true, true, nbtSuffix);
            }
            try {
                int m = Integer.parseInt(metaToken);
                boolean wild = (m == OreDictionary.WILDCARD_VALUE || m < 0);
                return new ParsedItemKey(s.substring(0, lastColon).trim(), wild ? OreDictionary.WILDCARD_VALUE : m, true, wild, nbtSuffix);
            } catch (NumberFormatException ignored) {
            }
        }
        if (!s.contains(":")) {
            s = "minecraft:" + s;
        }
        return new ParsedItemKey(s, 0, false, false, nbtSuffix);
    }

    public static ItemStack resolveStack(String keyOrOre) {
        if (keyOrOre == null || keyOrOre.trim().isEmpty()) return null;
        String trimmed = keyOrOre.trim();
        if (!trimmed.contains(":") && !trimmed.contains("@") && !trimmed.contains("{")) {
            try {
                if (OreDictionary.doesOreNameExist(trimmed)) {
                    List<ItemStack> ores = OreDictionary.getOres(trimmed);
                    if (ores != null) {
                        for (ItemStack s : ores) {
                            if (!isEmpty(s)) {
                                ItemStack copy = s.copy();
                                copy.stackSize = 1;
                                if (copy.getItemDamage() == OreDictionary.WILDCARD_VALUE) {
                                    copy.setItemDamage(0);
                                }
                                return copy;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        ParsedItemKey parsed = parseItemKey(trimmed);
        if (parsed.registryName().isEmpty()) return null;
        try {
            Item item = GameData.getItemRegistry().getObject(parsed.registryName());
            if (item != null) {
                int safeMeta = parsed.isWildcard() ? 0 : parsed.meta();
                return new ItemStack(item, 1, safeMeta);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static String resolveDisplayName(String itemKey) {
        if (itemKey == null || itemKey.isEmpty()) return "";
        ParsedItemKey parsed = parseItemKey(itemKey);
        if (parsed.isWildcard() && !parsed.hasNbt()) {
            return itemKey;
        }
        ItemStack stack = resolveStack(itemKey);
        if (!isEmpty(stack)) {
            try {
                String baseName = stack.getDisplayName();
                if (baseName != null && !baseName.isEmpty()) {
                    if (parsed.hasNbt()) {
                        String badge = formatShortNbtBadge(parsed.nbtSuffix());
                        if (!badge.isEmpty() && !baseName.contains(badge)) {
                            return baseName + " " + badge;
                        }
                    }
                    return baseName;
                }
            } catch (Throwable ignored) {
            }
        }
        return itemKey;
    }

    public static String normalizeQueryToItemKey(String rawQuery) {
        if (rawQuery == null || rawQuery.trim().isEmpty()) return "";
        String trimmed = rawQuery.trim();
        ParsedItemKey parsed = parseItemKey(trimmed);
        // Never drop explicit NBT suffix or wildcard marker when normalizing GT/addon queries
        if (parsed.hasNbt() || parsed.isWildcard()) {
            return parsed.canonicalKey();
        }
        ItemStack stack = resolveStack(trimmed);
        if (!isEmpty(stack)) {
            String key = itemKey(stack);
            if (!key.isEmpty()) {
                // If caller gave an explicit meta (e.g. @17305), preserve it even if live stack differed
                if (parsed.hasExplicitMeta() && isGregTechOrAddonKey(parsed.registryName())
                        && !key.contains("@" + parsed.meta())) {
                    return parsed.canonicalKey();
                }
                return key;
            }
        }
        return parsed.canonicalKey();
    }

    public static String describeGregTechMetaItem(ItemStack stack) {
        if (!isGregTechMetaItem(stack)) return "";
        StringBuilder sb = new StringBuilder();
        String key = itemKey(stack);
        sb.append("GT5 MetaItem (").append(key).append(", meta=").append(stack.getItemDamage()).append(")");
        try {
            Class<?> unif = Class.forName("gregtech.api.util.GT_OreDictUnificator");
            Method getAssoc = unif.getMethod("getAssociation", ItemStack.class);
            Object assoc = getAssoc.invoke(null, stack);
            if (assoc != null) {
                Object prefix = readField(assoc, "mPrefix");
                Object mat = readField(assoc, "mMaterial");
                if (prefix != null) sb.append(", prefix=").append(prefix.toString());
                if (mat != null) {
                    Object realMat = readField(mat, "mMaterial");
                    Object mObj = realMat != null ? realMat : mat;
                    sb.append(", material=").append(mObj.toString());
                    Object formula = readField(mObj, "mChemicalFormula");
                    if (formula != null && !formula.toString().trim().isEmpty()) {
                        sb.append(" (").append(formula.toString().trim()).append(")");
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    /**
     * Inspects a 1.7.10 GregTech 5 / GTNH / BartWorks / GT-addon ore TileEntity by reading
     * TileEntity NBT short tag "m" first (authoritative), falling back to mMetaData field,
     * reconstructing ItemStack(block, 1, mMetaData), and returning display name + OreDict tags.
     */
    public static GtOreTileInfo inspectGregTechOreTile(TileEntity te, Block block) {
        if (te == null || block == null) return null;
        String cls = te.getClass().getName().toLowerCase(Locale.ROOT);
        String blockReg = registryNameOf(block).toLowerCase(Locale.ROOT);
        boolean isGtOre = cls.contains("tileentityores") || cls.contains("gt_tileentity_ores")
                || cls.contains("tileentitymetageneratedblock")
                || blockReg.contains("gt.blockores") || blockReg.contains("bw.blockores")
                || (isGregTechOrAddonKey(blockReg) && blockReg.contains("ores"));
        if (!isGtOre) return null;

        int oreMeta = -1;
        Boolean isNatural = null;
        // Read NBT first (authoritative for GT5 / GT addons)
        try {
            NBTTagCompound tag = new NBTTagCompound();
            te.writeToNBT(tag);
            if (tag.hasKey("m")) {
                oreMeta = tag.getShort("m") & 0xFFFF;
            }
            if (tag.hasKey("n")) {
                isNatural = Boolean.valueOf(tag.getBoolean("n"));
            }
        } catch (Throwable ignored) {
        }
        if (oreMeta <= 0) {
            Object metaField = readField(te, "mMetaData");
            if (metaField instanceof Number) {
                oreMeta = ((Number) metaField).intValue() & 0xFFFF;
            }
        }
        if (isNatural == null) {
            Object natField = readField(te, "mNatural");
            if (natField instanceof Boolean) {
                isNatural = (Boolean) natField;
            }
        }
        if (oreMeta <= 0) return null;

        ItemStack oreStack = null;
        try {
            oreStack = new ItemStack(block, 1, oreMeta);
            if (isEmpty(oreStack)) oreStack = null;
        } catch (Throwable ignored) {
        }

        String reg = registryNameOf(block);
        String key = oreStack != null ? itemKey(oreStack)
                : ((reg.isEmpty() ? "gregtech:gt.blockores" : reg) + "@" + oreMeta);
        String displayName = oreStack != null ? oreStack.getDisplayName() : key;

        List<String> tags = new ArrayList<String>();
        if (oreStack != null) {
            try {
                for (int oreId : OreDictionary.getOreIDs(oreStack)) {
                    String n = OreDictionary.getOreName(oreId);
                    if (n != null && !n.isEmpty() && !tags.contains(n)) tags.add(n);
                }
            } catch (Throwable ignored) {
            }
        }

        boolean isSmall = oreMeta >= 16000;
        int baseMeta = isSmall ? (oreMeta - 16000) : oreMeta;
        int stoneTypeIdx = baseMeta / 1000;
        int materialId = baseMeta % 1000;
        String[] stoneNames = {"Stone", "Netherrack", "Endstone", "Black Granite", "Red Granite", "Marble", "Basalt"};
        String stone = (stoneTypeIdx >= 0 && stoneTypeIdx < stoneNames.length) ? stoneNames[stoneTypeIdx] : ("Type " + stoneTypeIdx);

        StringBuilder summary = new StringBuilder();
        summary.append(isSmall ? "GT5 Small Ore" : "GT5 Ore")
                .append(" (m=").append(oreMeta)
                .append(", matID=").append(materialId)
                .append(", host=").append(stone);
        if (isNatural != null) {
            summary.append(", natural=").append(isNatural.booleanValue());
        }
        summary.append(")");
        if (oreStack != null) {
            String assoc = describeGregTechMetaItem(oreStack);
            if (!assoc.isEmpty()) summary.append(" | ").append(assoc);
        }
        return new GtOreTileInfo(oreMeta, key, displayName, oreStack, tags, summary.toString());
    }

    public static MetaTileEntityInfo inspectMetaTileEntity(TileEntity te) {
        if (te == null) return null;
        String cls = te.getClass().getName();
        if (!cls.contains("gregtech") && !cls.contains("BaseMetaTileEntity") && !cls.contains("IGregTechTileEntity")) {
            return null;
        }
        try {
            Object mte = invokeNoArg(te, "getMetaTileEntity");
            if (mte == null) return null;
            Object idNum = invokeNoArg(te, "getMetaTileID");
            Object invName = invokeNoArg(te, "getInventoryName");
            String mteId = "gregtech:gt.blockmachines" + (idNum != null ? "@" + idNum : "");

            ItemStack icon = null;
            Method getStackForm = findMethod(mte.getClass(), "getStackForm", long.class);
            if (getStackForm != null) {
                Object res = getStackForm.invoke(mte, Long.valueOf(1L));
                if (res instanceof ItemStack) icon = (ItemStack) res;
            }
            if (!isEmpty(icon)) {
                mteId = itemKey(icon);
            }
            String displayName = !isEmpty(icon) ? icon.getDisplayName() : (invName != null ? invName.toString() : mteId);

            Boolean formed = null;
            Object mMachine = readField(mte, "mMachine");
            if (mMachine instanceof Boolean) {
                formed = (Boolean) mMachine;
            }

            StringBuilder extra = new StringBuilder("GT5 MetaTileEntity: ").append(invName != null ? invName : mteId);
            if (idNum != null) extra.append(" (ID=").append(idNum).append(")");
            if (formed != null) {
                extra.append(formed.booleanValue() ? " [Multiblock FORMED]" : " [Multiblock INCOMPLETE]");
            }
            Object tier = readField(mte, "mTier");
            if (tier instanceof Number) {
                extra.append(" | Tier=").append(tierName(((Number) tier).intValue()));
            }
            return new MetaTileEntityInfo(mteId, displayName, icon, formed, extra.toString());
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean isGregTechCraftingTool(String itemKey) {
        if (itemKey == null) return false;
        String lower = itemKey.toLowerCase(Locale.ROOT);
        int brace = lower.indexOf('{');
        if (brace >= 0) lower = lower.substring(0, brace);
        int at = lower.indexOf('@');
        if (at >= 0) lower = lower.substring(0, at);
        return lower.startsWith("gregtech:gt.metatool") || lower.contains("gt.metatool")
                || lower.contains("meta_tool")
                || ((lower.startsWith("miscutils:") || lower.startsWith("gtplusplus:") || lower.startsWith("bartworks:"))
                && lower.contains("tool"));
    }

    /**
     * Safely indexes GregTech 5 / GTNH GT_Recipe.GT_Recipe_Map.sMappings via reflection,
     * preserving NBT-first metadata+NBT keys on all GT/addon inputs and outputs.
     */
    public static List<RecipeData.RecipeEntry> collectGregTech5MachineRecipes(int maxTotalRecipes) {
        List<RecipeData.RecipeEntry> out = new ArrayList<RecipeData.RecipeEntry>();
        try {
            Class<?> mapCls = Class.forName("gregtech.api.util.GT_Recipe$GT_Recipe_Map");
            Field sMappings = mapCls.getField("sMappings");
            Object mappingsObj = sMappings.get(null);
            if (!(mappingsObj instanceof Collection)) return out;

            int counter = 0;
            for (Object map : (Collection<?>) mappingsObj) {
                if (out.size() >= maxTotalRecipes) break;
                if (map == null) continue;
                Object nameObj = readField(map, "mUnlocalizedName");
                String mapName = nameObj != null ? nameObj.toString() : "gt5_machine";
                String mapLower = mapName.toLowerCase(Locale.ROOT);
                if (mapLower.contains("macerator") || mapLower.contains("arcfurnace") || mapLower.contains("extractor")
                        || mapLower.contains("centrifuge") || mapLower.contains("electrolyzer")) {
                    continue;
                }
                Object listObj = readField(map, "mRecipeList");
                if (!(listObj instanceof Collection)) continue;
                for (Object gtRecipe : (Collection<?>) listObj) {
                    if (out.size() >= maxTotalRecipes) break;
                    if (gtRecipe == null) continue;
                    Object outputsObj = readField(gtRecipe, "mOutputs");
                    if (!(outputsObj instanceof ItemStack[])) continue;
                    ItemStack[] outputs = (ItemStack[]) outputsObj;
                    if (outputs.length == 0 || isEmpty(outputs[0])) continue;
                    String outKey = itemKey(outputs[0]);
                    if (outKey.isEmpty()) continue;

                    Object inputsObj = readField(gtRecipe, "mInputs");
                    if (!(inputsObj instanceof ItemStack[])) continue;
                    List<RecipeData.IngredientSlot> slots = new ArrayList<RecipeData.IngredientSlot>();
                    for (ItemStack in : (ItemStack[]) inputsObj) {
                        if (isEmpty(in)) continue;
                        String k = itemKey(in);
                        if (k.isEmpty()) continue;
                        if (k.toLowerCase(Locale.ROOT).contains("integrated_circuit")) continue;
                        slots.add(new RecipeData.IngredientSlot(Collections.singletonList(k), Math.max(1L, in.stackSize), k));
                    }
                    if (slots.isEmpty()) continue;

                    out.add(new RecipeData.RecipeEntry(
                            "gregtech:" + mapName + "_" + (counter++),
                            outKey,
                            Math.max(1, outputs[0].stackSize),
                            RecipeData.RecipeCategory.MODDED_GENERIC,
                            "GT5 " + mapName,
                            slots
                    ));
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String sanitizeNbtVal(String val) {
        if (val == null) return "";
        String s = stripMcColors(val).replace('\r', ' ').replace('\n', ' ')
                .replace(',', ';').replace('{', '(').replace('}', ')').trim();
        if (s.length() > 48) s = s.substring(0, 48);
        return s;
    }

    private static String stripMcColors(String s) {
        return s == null ? "" : s.replaceAll("§[0-9a-fk-orA-FK-OR]", "");
    }

    private static String tierName(int tier) {
        String[] tiers = {"ULV", "LV", "MV", "HV", "EV", "IV", "LuV", "ZPM", "UV", "UHV", "UEV", "UIV", "UMV", "UXV", "MAX"};
        return (tier >= 0 && tier < tiers.length) ? tiers[tier] : ("T" + tier);
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        try {
            Method m = cls.getMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object invokeNoArg(Object target, String name) {
        if (target == null) return null;
        try {
            Method m = target.getClass().getMethod(name);
            m.setAccessible(true);
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object readField(Object target, String name) {
        if (target == null) return null;
        Class<?> c = target.getClass();
        while (c != null && c != Object.class) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (Throwable ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }
}
