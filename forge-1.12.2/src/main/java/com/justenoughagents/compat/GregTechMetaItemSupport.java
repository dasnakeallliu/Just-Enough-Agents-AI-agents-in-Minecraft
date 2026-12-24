package com.justenoughagents.compat;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.oredict.OreDictionary;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Reflection-safe support for GregTech 1.12.2 (GTCE / GTCEu) and GregTech addons
 * (GT Additions, Gregicality, GCyM, GCyS, GTQT, GTFO, Nomi Labs, Supersymmetry, TJ, etc.)
 * in pure Java 8.
 *
 * For any GregTech or GT-addon ItemStack, identity/metadata/NBT keys are derived from
 * ItemStack#writeToNBT(new NBTTagCompound()) (id / Damage / tag) rather than bare registry name.
 * Zero hard dependency on GregTech — safely no-ops when GregTech is not installed.
 */
public final class GregTechMetaItemSupport {
    private static final Pattern NBT_SUFFIX_PATTERN = Pattern.compile(":([1-9]|1[0-2])$");

    private static final Set<String> GT_NAMESPACES = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "gregtech",
            "gtadditions",
            "gregicality",
            "gcym",
            "gcys",
            "gtqtcore",
            "gtqt",
            "gtfo",
            "gregtechfoodoption",
            "gregtech_food_option",
            "nomilabs",
            "susy",
            "susycore",
            "supersymmetry",
            "tj",
            "multiblocktweaker",
            "gregification",
            "gtlitecore",
            "gtbcs",
            "gtna",
            "gtexpert",
            "gregtechdrawers"
    )));

    private static final String[] GT_CLASS_PREFIXES = {
            "gregtech.",
            "gregicality.",
            "gtqt.",
            "gtadditions.",
            "gregtechfoodoption.",
            "gtfo.",
            "nomilabs.",
            "supersymmetry.",
            "susy.",
            "tj.",
            "multiblocktweaker.",
            "gtlitecore.",
            "keqing.",
            "serenibyss."
    };

    private static final Set<String> VOLATILE_ROOT_TAGS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "Charge", "MaxCharge", "charge", "maxCharge",
            "Energy", "energy", "RepairCost", "HideFlags",
            "DisallowContainerItem", "ench", "AttributeModifiers",
            "Damage", "Unbreakable"
    )));

    private static final Set<String> VOLATILE_TOOL_TAGS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "Damage"
    )));

    private static final Set<String> VOLATILE_DISPLAY_TAGS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "Lore"
    )));

    public static final class ParsedItemKey {
        private final String registryName;
        private final int meta;
        private final boolean hasExplicitMeta;
        private final boolean wildcardMeta;
        private final String nbtKey;

        public ParsedItemKey(String registryName, int meta, boolean hasExplicitMeta) {
            this(registryName, meta, hasExplicitMeta, meta == OreDictionary.WILDCARD_VALUE, "");
        }

        public ParsedItemKey(String registryName, int meta, boolean hasExplicitMeta,
                             boolean wildcardMeta, String nbtKey) {
            this.registryName = registryName == null ? "" : registryName;
            this.meta = meta;
            this.hasExplicitMeta = hasExplicitMeta;
            this.wildcardMeta = wildcardMeta;
            this.nbtKey = nbtKey == null ? "" : nbtKey;
        }

        public String registryName() { return registryName; }
        public int meta() { return meta; }
        public boolean hasExplicitMeta() { return hasExplicitMeta; }
        public boolean wildcardMeta() { return wildcardMeta; }
        public String nbtKey() { return nbtKey; }
        public boolean hasNbt() { return !nbtKey.isEmpty(); }

        public String toCanonicalKey() {
            StringBuilder sb = new StringBuilder(registryName);
            if (wildcardMeta) {
                sb.append("@*");
            } else if (hasExplicitMeta) {
                sb.append("@").append(meta);
            }
            if (!nbtKey.isEmpty()) {
                sb.append(nbtKey);
            }
            return sb.toString();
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
            this.iconStack = iconStack == null ? ItemStack.EMPTY : iconStack;
            this.structureFormed = structureFormed;
            this.extraSummary = extraSummary == null ? "" : extraSummary;
        }

        public String metaTileId() { return metaTileId; }
        public String displayName() { return displayName; }
        public ItemStack iconStack() { return iconStack; }
        public Boolean structureFormed() { return structureFormed; }
        public String extraSummary() { return extraSummary; }
    }

    private GregTechMetaItemSupport() {
    }

    /**
     * Returns true if the given registry ID (possibly with @meta / {nbt}) or mod namespace
     * belongs to GregTech 1.12.2 (GTCE/GTCEu) or a known GregTech addon.
     */
    public static boolean isGregTechOrAddonId(String rawId) {
        if (rawId == null || rawId.trim().isEmpty()) return false;
        String base = stripMetaAndNbt(rawId.trim()).toLowerCase(Locale.ROOT);
        int colon = base.indexOf(':');
        if (colon > 0) {
            String ns = base.substring(0, colon);
            String path = base.substring(colon + 1);
            if (GT_NAMESPACES.contains(ns)) return true;
            if (path.startsWith("meta_") || path.contains("metaitem") || path.contains("metatool")
                    || path.contains("metatileentity") || path.startsWith("gt_")) {
                return true;
            }
        } else {
            return GT_NAMESPACES.contains(base);
        }
        return false;
    }

    public static boolean hasGregTechIdentityTag(NBTTagCompound tag) {
        if (tag == null || tag.isEmpty()) return false;
        return tag.hasKey("GT.Tool") || tag.hasKey("GT.Behaviours")
                || tag.hasKey("GT.ToolStats") || tag.hasKey("GT.PartStats")
                || tag.hasKey("MetaTileEntity") || tag.hasKey("mMetaTileEntity");
    }

    /**
     * Returns true if the given ItemStack is a GregTech / GT-addon MetaItem, MaterialItem,
     * ToolMetaItem, MetaTileEntity, or carries GregTech identity NBT tags.
     */
    public static boolean isGregTechMetaItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        Item item = stack.getItem();
        if (item == null) return false;
        String cls = item.getClass().getName();
        for (String prefix : GT_CLASS_PREFIXES) {
            if (cls.startsWith(prefix)) return true;
        }
        ResourceLocation reg = item.getRegistryName();
        if (reg != null && isGregTechOrAddonId(reg.toString())) {
            return true;
        }
        try {
            if (stack.hasTagCompound() && hasGregTechIdentityTag(stack.getTagCompound())) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * Canonical metadata- and NBT-aware item key for 1.12.2:
     * - For GregTech &amp; GT-addon items: reads ItemStack#writeToNBT(new NBTTagCompound())
     *   (id / Damage / tag) so distinct meta or identity NBT items never collapse!
     *   Wildcard meta (32767) becomes "@*" (distinct from "@0" and bare registry ID).
     * - For non-GT items: returns "modid:name@meta" when subtypes or non-zero non-damageable meta,
     *   or "modid:name" for plain meta-0 or wildcard items.
     */
    public static String itemKey(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "";
        if (isGregTechMetaItem(stack)) {
            try {
                NBTTagCompound full = new NBTTagCompound();
                stack.writeToNBT(full);
                String fromNbt = itemKeyFromNbt(full);
                if (!fromNbt.isEmpty()) return fromNbt;
            } catch (Throwable ignored) {
            }
            Item item = stack.getItem();
            ResourceLocation key = item != null ? item.getRegistryName() : null;
            if (key == null) return "";
            NBTTagCompound tag = null;
            try {
                tag = stack.getTagCompound();
            } catch (Throwable ignored) {
            }
            return formatCanonicalGtKey(key.toString(), stack.getMetadata(), tag);
        }
        Item item = stack.getItem();
        ResourceLocation key = item.getRegistryName();
        if (key == null) return "";
        int meta = stack.getMetadata();
        if (meta == OreDictionary.WILDCARD_VALUE || meta < 0) {
            return key.toString();
        }
        boolean useMeta = item.getHasSubtypes() || (meta > 0 && !item.isDamageable());
        if (useMeta && meta > 0) {
            return key.toString() + "@" + meta;
        }
        return key.toString();
    }

    /**
     * Derives a canonical metadata- and NBT-aware key directly from a serialized
     * ItemStack NBTTagCompound (the exact format produced by ItemStack#writeToNBT).
     */
    public static String itemKeyFromNbt(NBTTagCompound stackNbt) {
        if (stackNbt == null || stackNbt.isEmpty()) return "";
        String id = stackNbt.getString("id");
        if (id == null || id.trim().isEmpty()) return "";
        id = id.trim();
        int damage = stackNbt.hasKey("Damage") ? stackNbt.getInteger("Damage") : 0;
        NBTTagCompound tag = stackNbt.hasKey("tag", 10) ? stackNbt.getCompoundTag("tag") : null;
        if (isGregTechOrAddonId(id) || hasGregTechIdentityTag(tag)) {
            return formatCanonicalGtKey(id, damage, tag);
        }
        if (damage == OreDictionary.WILDCARD_VALUE || damage < 0) {
            return id;
        }
        return damage > 0 ? (id + "@" + damage) : id;
    }

    /**
     * Derives the same canonical metadata- and NBT-aware key from Better Questing / HQM JSON
     * item data (supports typed NBT-in-JSON suffixes like "Configuration:3", "Fluid:10", "FluidName:8").
     */
    public static String formatItemKeyFromJson(String rawId, int damage, JsonObject tagObj) {
        if (rawId == null || rawId.trim().isEmpty()) return "";
        String id = rawId.trim();
        String nbtKey = formatJsonTagKey(tagObj, 0, "");
        boolean isGt = isGregTechOrAddonId(id) || hasGregTechJsonIdentityTag(tagObj);
        if (isGt) {
            if (damage == OreDictionary.WILDCARD_VALUE || damage < 0) {
                return id + "@*" + nbtKey;
            }
            return id + "@" + damage + nbtKey;
        }
        if (damage == OreDictionary.WILDCARD_VALUE || damage < 0) {
            return id + nbtKey;
        }
        if (damage > 0) {
            return id + "@" + damage + nbtKey;
        }
        return id + nbtKey;
    }

    public static String formatCanonicalGtKey(String id, int damage, NBTTagCompound tag) {
        String base = id.trim();
        String nbtKey = formatNbtCompoundKey(tag, 0, "");
        if (damage == OreDictionary.WILDCARD_VALUE || damage < 0) {
            return base + "@*" + nbtKey;
        }
        return base + "@" + damage + nbtKey;
    }

    /**
     * Parses "modid:name@meta{nbt}", "modid:name@*", "modid:name:meta{nbt}", or plain "modid:name"
     * into registry name, metadata, wildcard flag, and canonical NBT suffix.
     */
    public static ParsedItemKey parseItemKey(String rawKey) {
        if (rawKey == null) return new ParsedItemKey("", 0, false, false, "");
        String s = rawKey.trim();
        if (s.isEmpty()) return new ParsedItemKey("", 0, false, false, "");

        String nbtKey = "";
        int brace = s.indexOf('{');
        if (brace >= 0 && s.endsWith("}")) {
            nbtKey = s.substring(brace).trim();
            s = s.substring(0, brace).trim();
        }

        int at = s.lastIndexOf('@');
        if (at > 0 && at < s.length() - 1) {
            String metaStr = s.substring(at + 1).trim();
            if ("*".equals(metaStr)) {
                return new ParsedItemKey(s.substring(0, at).trim(), OreDictionary.WILDCARD_VALUE, true, true, nbtKey);
            }
            try {
                int m = Integer.parseInt(metaStr);
                if (m == OreDictionary.WILDCARD_VALUE) {
                    return new ParsedItemKey(s.substring(0, at).trim(), OreDictionary.WILDCARD_VALUE, true, true, nbtKey);
                }
                return new ParsedItemKey(s.substring(0, at).trim(), Math.max(0, m), true, false, nbtKey);
            } catch (NumberFormatException ignored) {
            }
        }
        // Also support CraftTweaker-style "modid:name:meta" (3 colon-separated parts)
        int firstColon = s.indexOf(':');
        int lastColon = s.lastIndexOf(':');
        if (firstColon > 0 && lastColon > firstColon && lastColon < s.length() - 1) {
            String maybeMeta = s.substring(lastColon + 1).trim();
            if ("*".equals(maybeMeta)) {
                return new ParsedItemKey(s.substring(0, lastColon).trim(), OreDictionary.WILDCARD_VALUE, true, true, nbtKey);
            }
            try {
                int m = Integer.parseInt(maybeMeta);
                if (m == OreDictionary.WILDCARD_VALUE) {
                    return new ParsedItemKey(s.substring(0, lastColon).trim(), OreDictionary.WILDCARD_VALUE, true, true, nbtKey);
                }
                return new ParsedItemKey(s.substring(0, lastColon).trim(), Math.max(0, m), true, false, nbtKey);
            } catch (NumberFormatException ignored) {
            }
        }
        if (!s.contains(":")) {
            s = "minecraft:" + s;
        }
        return new ParsedItemKey(s, 0, false, false, nbtKey);
    }

    /**
     * Resolves an ItemStack from a metadata/NBT-aware key ("gregtech:meta_item_1@127{...}") or OreDict name ("plateSteel").
     */
    public static ItemStack resolveStack(String keyOrOre) {
        if (keyOrOre == null || keyOrOre.trim().isEmpty()) return ItemStack.EMPTY;
        String trimmed = keyOrOre.trim();
        // If no colon, @, or {, try OreDictionary first (e.g. "plateSteel", "circuitLv", "ingotBronze")
        if (!trimmed.contains(":") && !trimmed.contains("@") && !trimmed.contains("{")) {
            try {
                if (OreDictionary.doesOreNameExist(trimmed)) {
                    List<ItemStack> ores = OreDictionary.getOres(trimmed);
                    if (ores != null && !ores.isEmpty()) {
                        for (ItemStack s : ores) {
                            if (s != null && !s.isEmpty()) {
                                ItemStack copy = s.copy();
                                copy.setCount(1);
                                if (copy.getMetadata() == OreDictionary.WILDCARD_VALUE) {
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
        if (parsed.registryName().isEmpty()) return ItemStack.EMPTY;
        try {
            Item item = ForgeRegistries.ITEMS.getValue(new ResourceLocation(parsed.registryName()));
            if (item != null) {
                int meta = parsed.wildcardMeta() ? 0 : parsed.meta();
                return new ItemStack(item, 1, meta);
            }
        } catch (Throwable ignored) {
        }
        return ItemStack.EMPTY;
    }

    /**
     * Resolves a user-friendly display name for a metadata/NBT-aware key.
     * Safely falls back to the raw key when headless or when the item is unavailable.
     */
    public static String resolveDisplayName(String itemKey) {
        if (itemKey == null || itemKey.isEmpty()) return "";
        ParsedItemKey parsed = parseItemKey(itemKey);
        ItemStack stack = resolveStack(itemKey);
        if (!stack.isEmpty()) {
            try {
                String dn = stack.getDisplayName();
                if (dn != null && !dn.trim().isEmpty()) {
                    if (parsed.hasNbt() && !dn.contains(parsed.nbtKey())) {
                        return dn + " " + parsed.nbtKey();
                    }
                    return dn;
                }
            } catch (Throwable ignored) {
            }
        }
        return itemKey;
    }

    /**
     * Resolves an input string (which may be an OreDict name like "plateSteel", CraftTweaker "mod:item:meta",
     * or GT NBT key "gregtech:meta_item_1@461{Configuration=2}") into a canonical itemKey
     * WITHOUT stripping @meta, @*, or {nbt}.
     */
    public static String normalizeQueryToItemKey(String rawQuery) {
        if (rawQuery == null || rawQuery.trim().isEmpty()) return "";
        String trimmed = rawQuery.trim();
        if (trimmed.contains(":") || trimmed.contains("@") || trimmed.contains("{")) {
            ParsedItemKey parsed = parseItemKey(trimmed);
            if (parsed.hasNbt() || parsed.wildcardMeta()) {
                return parsed.toCanonicalKey();
            }
            if (isGregTechOrAddonId(parsed.registryName()) && parsed.hasExplicitMeta()) {
                return parsed.registryName() + "@" + parsed.meta();
            }
            ItemStack stack = resolveStack(trimmed);
            if (!stack.isEmpty()) {
                String key = itemKey(stack);
                if (!key.isEmpty()) return key;
            }
            return parsed.toCanonicalKey();
        }
        ItemStack stack = resolveStack(trimmed);
        if (!stack.isEmpty()) {
            String key = itemKey(stack);
            if (!key.isEmpty()) return key;
        }
        ParsedItemKey parsed = parseItemKey(trimmed);
        return parsed.toCanonicalKey();
    }

    /**
     * Inspects a GregTech / GT-addon MetaItem or MetaPrefixItem via safe reflection and returns a concise
     * summary of its metadata, NBT identity tags, unlocalized MetaValueItem name, OrePrefix, and Material.
     */
    public static String describeGregTechMetaItem(ItemStack stack) {
        if (!isGregTechMetaItem(stack)) return "";
        Item item = stack.getItem();
        StringBuilder sb = new StringBuilder();
        sb.append("GregTech MetaItem (meta=").append(stack.getMetadata()).append(")");
        try {
            if (stack.hasTagCompound()) {
                String nbtKey = formatNbtCompoundKey(stack.getTagCompound(), 0, "");
                if (!nbtKey.isEmpty()) {
                    sb.append(", nbt=").append(nbtKey);
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Method getItem = findMethod(item.getClass(), "getItem", ItemStack.class);
            if (getItem != null) {
                Object mvi = getItem.invoke(item, stack);
                if (mvi != null) {
                    Object unloc = invokeNoArg(mvi, "getUnlocalizedName");
                    if (unloc == null) unloc = readField(mvi, "unlocalizedName");
                    if (unloc != null) sb.append(", name=").append(unloc);
                }
            }
            Object prefix = invokeNoArg(item, "getOrePrefix");
            if (prefix != null) {
                Object pName = readField(prefix, "name");
                sb.append(", prefix=").append(pName != null ? pName : prefix.toString());
            }
            Method getMat = findMethod(item.getClass(), "getMaterial", ItemStack.class);
            if (getMat != null) {
                Object mat = getMat.invoke(item, stack);
                if (mat != null) {
                    sb.append(", material=").append(mat.toString());
                    Object formula = invokeNoArg(mat, "getChemicalFormula");
                    if (formula != null && !formula.toString().trim().isEmpty()) {
                        sb.append(" (").append(formula.toString().trim()).append(")");
                    }
                }
            } else {
                try {
                    Class<?> unifier = Class.forName("gregtech.api.unification.OreDictUnifier");
                    Method get = unifier.getMethod("get", ItemStack.class);
                    Object unifStack = get.invoke(null, stack);
                    if (unifStack != null) {
                        Object p = readField(unifStack, "orePrefix");
                        Object m = readField(unifStack, "material");
                        if (p != null) sb.append(", prefix=").append(p.toString());
                        if (m != null) {
                            sb.append(", material=").append(m.toString());
                            Object formula = invokeNoArg(m, "getChemicalFormula");
                            if (formula != null && !formula.toString().trim().isEmpty()) {
                                sb.append(" (").append(formula.toString().trim()).append(")");
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    /**
     * Inspects an in-world TileEntity to check if it is a GregTech MetaTileEntityHolder / IGregTechTileEntity.
     */
    public static MetaTileEntityInfo inspectMetaTileEntity(TileEntity te) {
        if (te == null) return null;
        String cls = te.getClass().getName();
        if (!cls.contains("gregtech") && !cls.contains("MetaTileEntity") && !cls.contains("gcym") && !cls.contains("gtqt")) {
            return null;
        }
        try {
            Object mte = invokeNoArg(te, "getMetaTileEntity");
            if (mte == null) return null;
            Object idObj = readField(mte, "metaTileEntityId");
            if (idObj == null) idObj = invokeNoArg(mte, "getMetaName");
            String rawMteId = idObj != null ? idObj.toString() : "gregtech:machine";
            String mteId = rawMteId;

            ItemStack icon = ItemStack.EMPTY;
            Object stackObj = invokeNoArg(mte, "getStackForm");
            if (stackObj instanceof ItemStack) {
                icon = (ItemStack) stackObj;
                if (!icon.isEmpty()) {
                    String iconKey = itemKey(icon);
                    if (!iconKey.isEmpty()) mteId = iconKey;
                }
            }
            String displayName = !icon.isEmpty() ? icon.getDisplayName() : rawMteId;

            Boolean formed = null;
            Method isFormed = findMethod(mte.getClass(), "isStructureFormed");
            if (isFormed != null) {
                Object res = isFormed.invoke(mte);
                if (res instanceof Boolean) formed = (Boolean) res;
            }

            StringBuilder extra = new StringBuilder("GT MetaTileEntity: ").append(rawMteId);
            if (!mteId.equals(rawMteId)) {
                extra.append(" (").append(mteId).append(")");
            }
            if (formed != null) {
                extra.append(formed.booleanValue() ? " [Multiblock FORMED]" : " [Multiblock INCOMPLETE]");
            }
            Object tier = invokeNoArg(mte, "getTier");
            if (tier instanceof Number) {
                extra.append(" | Tier=").append(tierName(((Number) tier).intValue()));
            }
            return new MetaTileEntityInfo(mteId, displayName, icon, formed, extra.toString());
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Strict defense-in-depth key equality check for GregTech and GT-addon items.
     * Returns true for non-GT pairs (unless either carries {nbt} or @*), and requires exact
     * normalized canonical key equality when either key belongs to GregTech / a GT addon.
     */
    public static boolean keysMatchForGt(String requestedKey, String candidateKey) {
        if (requestedKey == null || candidateKey == null) return false;
        String req = requestedKey.trim();
        String cand = candidateKey.trim();
        boolean strict = isGregTechOrAddonId(req) || isGregTechOrAddonId(cand)
                || req.contains("{") || cand.contains("{")
                || req.endsWith("@*") || cand.endsWith("@*");
        if (!strict) {
            return true;
        }
        String normReq = normalizeQueryToItemKey(req);
        String normCand = normalizeQueryToItemKey(cand);
        return !normReq.isEmpty() && normReq.equals(normCand);
    }

    /**
     * Returns true if a GregTech / GT-addon MetaItem / ToolMetaItem is a reusable crafting tool.
     */
    public static boolean isGregTechCraftingTool(String itemKey) {
        if (itemKey == null) return false;
        String base = stripMetaAndNbt(itemKey).toLowerCase(Locale.ROOT);
        if (base.contains("meta_tool") || base.contains("gt_tool")) return true;
        return itemKey.contains("GT.Tool=") || itemKey.contains("GT.ToolStats=");
    }

    /**
     * Extracts GregTech machine recipes (Assembler, Wiremill, Bender, Lathe, EBF, etc.)
     * via safe reflection over gregtech.api.recipes.RecipeMap.getRecipeMaps().
     */
    public static List<com.justenoughagents.crafting.RecipeData.RecipeEntry> collectGregTechMachineRecipes(int maxTotalRecipes) {
        List<com.justenoughagents.crafting.RecipeData.RecipeEntry> out = new ArrayList<com.justenoughagents.crafting.RecipeData.RecipeEntry>();
        try {
            Class<?> recipeMapCls = Class.forName("gregtech.api.recipes.RecipeMap");
            Method getMaps = recipeMapCls.getMethod("getRecipeMaps");
            Object mapsObj = getMaps.invoke(null);
            if (!(mapsObj instanceof Iterable)) return out;

            int recipeCounter = 0;
            for (Object map : (Iterable<?>) mapsObj) {
                if (out.size() >= maxTotalRecipes) break;
                if (map == null) continue;
                Object mapNameObj = readField(map, "unlocalizedName");
                String mapName = mapNameObj != null ? mapNameObj.toString() : "gt_machine";
                String mapLower = mapName.toLowerCase(Locale.ROOT);
                if (mapLower.contains("macerator") || mapLower.contains("arc_furnace")
                        || mapLower.contains("extractor") || mapLower.contains("fluid_extractor")
                        || mapLower.contains("centrifuge") || mapLower.contains("electrolyzer")) {
                    continue;
                }

                Object recipeListObj = invokeNoArg(map, "getRecipeList");
                if (!(recipeListObj instanceof Iterable)) continue;

                for (Object gtRecipe : (Iterable<?>) recipeListObj) {
                    if (out.size() >= maxTotalRecipes) break;
                    if (gtRecipe == null) continue;
                    Object outputsObj = invokeNoArg(gtRecipe, "getOutputs");
                    if (!(outputsObj instanceof List)) continue;
                    List<?> outputs = (List<?>) outputsObj;
                    if (outputs.isEmpty() || !(outputs.get(0) instanceof ItemStack)) continue;
                    ItemStack outStack = (ItemStack) outputs.get(0);
                    if (outStack.isEmpty()) continue;
                    String outKey = itemKey(outStack);
                    if (outKey.isEmpty()) continue;

                    Object inputsObj = invokeNoArg(gtRecipe, "getInputs");
                    if (!(inputsObj instanceof List)) continue;
                    List<com.justenoughagents.crafting.RecipeData.IngredientSlot> slots =
                            new ArrayList<com.justenoughagents.crafting.RecipeData.IngredientSlot>();
                    for (Object inObj : (List<?>) inputsObj) {
                        if (inObj == null) continue;
                        Object isNonConsumed = invokeNoArg(inObj, "isNonConsumable");
                        if (Boolean.TRUE.equals(isNonConsumed)) continue;

                        Object countObj = invokeNoArg(inObj, "getAmount");
                        if (countObj == null) countObj = readField(inObj, "count");
                        long cnt = (countObj instanceof Number) ? Math.max(1L, ((Number) countObj).longValue()) : 1L;

                        Object stacksObj = invokeNoArg(inObj, "getInputStacks");
                        if (stacksObj == null) stacksObj = invokeNoArg(inObj, "getMatchingStacks");
                        List<String> cands = new ArrayList<String>();
                        if (stacksObj instanceof ItemStack[]) {
                            for (ItemStack s : (ItemStack[]) stacksObj) {
                                if (s != null && !s.isEmpty()) {
                                    String k = itemKey(s);
                                    if (!k.isEmpty() && !cands.contains(k)) cands.add(k);
                                    if (cands.size() >= 12) break;
                                }
                            }
                        } else if (stacksObj instanceof List) {
                            for (Object sObj : (List<?>) stacksObj) {
                                if (sObj instanceof ItemStack && !((ItemStack) sObj).isEmpty()) {
                                    String k = itemKey((ItemStack) sObj);
                                    if (!k.isEmpty() && !cands.contains(k)) cands.add(k);
                                    if (cands.size() >= 12) break;
                                }
                            }
                        }
                        if (!cands.isEmpty()) {
                            slots.add(new com.justenoughagents.crafting.RecipeData.IngredientSlot(cands, cnt, cands.get(0)));
                        }
                    }
                    if (slots.isEmpty()) continue;

                    out.add(new com.justenoughagents.crafting.RecipeData.RecipeEntry(
                            "gregtech:" + mapName + "_" + (recipeCounter++),
                            outKey,
                            Math.max(1, outStack.getCount()),
                            com.justenoughagents.crafting.RecipeData.RecipeCategory.MODDED_GENERIC,
                            "GT " + mapName,
                            slots
                    ));
                }
            }
        } catch (Throwable ignored) {
            // GregTech not installed or incompatible GT fork — safely skip
        }
        return out;
    }

    // -------------------------------------------------------------------------
    // Canonical deterministic NBT / JSON tag formatters (Java 8)
    // -------------------------------------------------------------------------

    private static String stripMetaAndNbt(String key) {
        int brace = key.indexOf('{');
        String s = brace >= 0 ? key.substring(0, brace) : key;
        int at = s.lastIndexOf('@');
        if (at > 0) s = s.substring(0, at);
        return s;
    }

    private static String formatNbtCompoundKey(NBTTagCompound tag, int depth, String parentKey) {
        if (tag == null || tag.isEmpty() || depth > 4) return "";
        TreeSet<String> sortedKeys = new TreeSet<String>(tag.getKeySet());
        List<String> parts = new ArrayList<String>();
        for (String k : sortedKeys) {
            if (isVolatileTagKey(k, depth, parentKey)) continue;
            NBTBase val = tag.getTag(k);
            if (val == null) continue;
            String formatted = formatNbtValue(val, depth, k);
            if (formatted != null && !formatted.isEmpty()) {
                parts.add(k + "=" + formatted);
            }
        }
        return parts.isEmpty() ? "" : ("{" + String.join(",", parts) + "}");
    }

    private static String formatNbtValue(NBTBase val, int depth, String keyName) {
        byte type = val.getId();
        switch (type) {
            case 1: // byte
            case 2: // short
            case 3: // int
            case 4: // long
            case 5: // float
            case 6: // double
                return stripNumericSuffix(val.toString());
            case 8: // string
                return val.toString();
            case 9: // list
                if (val instanceof NBTTagList) {
                    NBTTagList list = (NBTTagList) val;
                    if (list.isEmpty() || depth >= 4) return "";
                    List<String> items = new ArrayList<String>();
                    int cap = Math.min(8, list.tagCount());
                    for (int i = 0; i < cap; i++) {
                        String fv = formatNbtValue(list.get(i), depth + 1, keyName);
                        if (fv != null && !fv.isEmpty()) items.add(fv);
                    }
                    return items.isEmpty() ? "" : ("[" + String.join(",", items) + "]");
                }
                return "";
            case 10: // compound
                if (val instanceof NBTTagCompound) {
                    return formatNbtCompoundKey((NBTTagCompound) val, depth + 1, keyName);
                }
                return "";
            case 7: // byte[]
            case 11: // int[]
                return val.toString().replace(" ", "");
            default:
                return val.toString();
        }
    }

    private static boolean isVolatileTagKey(String key, int depth, String parentKey) {
        if (depth == 0) return VOLATILE_ROOT_TAGS.contains(key);
        if ("GT.Tool".equals(parentKey) || "GT.ToolStats".equals(parentKey) || "GT.PartStats".equals(parentKey)) {
            return VOLATILE_TOOL_TAGS.contains(key);
        }
        if ("display".equals(parentKey)) {
            return VOLATILE_DISPLAY_TAGS.contains(key);
        }
        return false;
    }

    private static boolean hasGregTechJsonIdentityTag(JsonObject tagObj) {
        if (tagObj == null) return false;
        for (Map.Entry<String, JsonElement> e : tagObj.entrySet()) {
            String k = stripNbtTypeSuffix(e.getKey());
            if ("GT.Tool".equals(k) || "GT.Behaviours".equals(k) || "GT.ToolStats".equals(k)
                    || "GT.PartStats".equals(k) || "MetaTileEntity".equals(k) || "mMetaTileEntity".equals(k)) {
                return true;
            }
        }
        return false;
    }

    private static String formatJsonTagKey(JsonObject obj, int depth, String parentKey) {
        if (obj == null || obj.entrySet().isEmpty() || depth > 4) return "";
        TreeMap<String, JsonElement> sorted = new TreeMap<String, JsonElement>();
        for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
            String k = stripNbtTypeSuffix(e.getKey());
            if (isVolatileTagKey(k, depth, parentKey)) continue;
            if (e.getValue() != null && !e.getValue().isJsonNull()) {
                sorted.put(k, e.getValue());
            }
        }
        List<String> parts = new ArrayList<String>();
        for (Map.Entry<String, JsonElement> e : sorted.entrySet()) {
            String formatted = formatJsonValue(e.getValue(), depth, e.getKey());
            if (formatted != null && !formatted.isEmpty()) {
                parts.add(e.getKey() + "=" + formatted);
            }
        }
        return parts.isEmpty() ? "" : ("{" + String.join(",", parts) + "}");
    }

    private static String formatJsonValue(JsonElement el, int depth, String keyName) {
        if (el == null || el.isJsonNull()) return "";
        if (el.isJsonPrimitive()) {
            if (el.getAsJsonPrimitive().isString()) {
                return "\"" + el.getAsString().replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
            }
            if (el.getAsJsonPrimitive().isBoolean()) {
                return el.getAsBoolean() ? "1" : "0";
            }
            return stripNumericSuffix(el.getAsString());
        }
        if (el.isJsonObject()) {
            return formatJsonTagKey(el.getAsJsonObject(), depth + 1, keyName);
        }
        if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            if (arr.size() == 0 || depth >= 4) return "";
            List<String> items = new ArrayList<String>();
            int cap = Math.min(8, arr.size());
            for (int i = 0; i < cap; i++) {
                String fv = formatJsonValue(arr.get(i), depth + 1, keyName);
                if (fv != null && !fv.isEmpty()) items.add(fv);
            }
            return items.isEmpty() ? "" : ("[" + String.join(",", items) + "]");
        }
        return "";
    }

    private static String stripNbtTypeSuffix(String key) {
        if (key == null) return "";
        return NBT_SUFFIX_PATTERN.matcher(key).replaceFirst("");
    }

    private static String stripNumericSuffix(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.length() > 1) {
            char last = s.charAt(s.length() - 1);
            if (last == 'b' || last == 'B' || last == 's' || last == 'S'
                    || last == 'l' || last == 'L' || last == 'f' || last == 'F'
                    || last == 'd' || last == 'D') {
                String head = s.substring(0, s.length() - 1);
                try {
                    Double.parseDouble(head);
                    return head;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return s;
    }

    private static String tierName(int tier) {
        String[] tiers = {"ULV", "LV", "MV", "HV", "EV", "IV", "LuV", "ZPM", "UV", "UHV", "UEV", "UIV", "UXV", "OpV", "MAX"};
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
                java.lang.reflect.Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (Throwable ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }
}
