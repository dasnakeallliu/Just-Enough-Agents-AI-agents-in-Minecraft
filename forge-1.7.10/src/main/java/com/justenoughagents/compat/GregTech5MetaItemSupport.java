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
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * Reflection-safe support for Minecraft 1.7.10 GregTech 5 / GT5u / GTNH MetaItems,
 * MetaTools, MetaTileEntities (IGregTechTileEntity / GT_MetaTileEntity_MultiBlockBase),
 * and metadata-qualified item keys (modid:name@meta) in pure Java 8.
 */
public final class GregTech5MetaItemSupport {
    public static final class ParsedItemKey {
        private final String registryName;
        private final int meta;
        private final boolean hasExplicitMeta;

        public ParsedItemKey(String registryName, int meta, boolean hasExplicitMeta) {
            this.registryName = registryName;
            this.meta = meta;
            this.hasExplicitMeta = hasExplicitMeta;
        }

        public String registryName() { return registryName; }
        public int meta() { return meta; }
        public boolean hasExplicitMeta() { return hasExplicitMeta; }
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

    public static boolean isGregTechMetaItem(ItemStack stack) {
        if (isEmpty(stack)) return false;
        Item item = stack.getItem();
        String cls = item.getClass().getName();
        if (cls.startsWith("gregtech.") || cls.startsWith("gtPlusPlus.") || cls.startsWith("com.github.bartimaeusnek.")
                || cls.startsWith("goodgenerator.") || cls.startsWith("com.github.technus.")) {
            return true;
        }
        String reg = registryNameOf(item).toLowerCase(Locale.ROOT);
        return reg.startsWith("gregtech:") || reg.contains("metaitem") || reg.contains("gt.blockmachines");
    }

    /**
     * Canonical metadata-aware item key for 1.7.10: "modid:name@meta" for MetaItems/subtypes/meta>0,
     * "modid:name" for plain meta-0 items or WILDCARD_VALUE (32767).
     */
    public static String itemKey(ItemStack stack) {
        if (isEmpty(stack)) return "";
        Item item = stack.getItem();
        String reg = registryNameOf(item);
        if (reg.isEmpty()) return "";
        int meta = stack.getItemDamage();
        if (meta == OreDictionary.WILDCARD_VALUE || meta < 0) {
            return reg;
        }
        boolean isGt = isGregTechMetaItem(stack);
        boolean useMeta = isGt || item.getHasSubtypes() || (meta > 0 && !item.isDamageable());
        if (useMeta && (meta > 0 || isGt)) {
            return reg + "@" + meta;
        }
        return reg;
    }

    public static ParsedItemKey parseItemKey(String rawKey) {
        if (rawKey == null) return new ParsedItemKey("", 0, false);
        String s = rawKey.trim();
        if (s.isEmpty()) return new ParsedItemKey("", 0, false);
        int at = s.lastIndexOf('@');
        if (at > 0 && at < s.length() - 1) {
            try {
                int m = Integer.parseInt(s.substring(at + 1).trim());
                return new ParsedItemKey(s.substring(0, at).trim(), Math.max(0, m), true);
            } catch (NumberFormatException ignored) {
            }
        }
        int firstColon = s.indexOf(':');
        int lastColon = s.lastIndexOf(':');
        if (firstColon > 0 && lastColon > firstColon && lastColon < s.length() - 1) {
            try {
                int m = Integer.parseInt(s.substring(lastColon + 1).trim());
                return new ParsedItemKey(s.substring(0, lastColon).trim(), Math.max(0, m), true);
            } catch (NumberFormatException ignored) {
            }
        }
        if (!s.contains(":")) {
            s = "minecraft:" + s;
        }
        return new ParsedItemKey(s, 0, false);
    }

    public static ItemStack resolveStack(String keyOrOre) {
        if (keyOrOre == null || keyOrOre.trim().isEmpty()) return null;
        String trimmed = keyOrOre.trim();
        if (!trimmed.contains(":") && !trimmed.contains("@")) {
            try {
                if (OreDictionary.doesOreNameExist(trimmed)) {
                    List<ItemStack> ores = OreDictionary.getOres(trimmed);
                    if (ores != null) {
                        for (ItemStack s : ores) {
                            if (!isEmpty(s)) {
                                int m = s.getItemDamage() == OreDictionary.WILDCARD_VALUE ? 0 : s.getItemDamage();
                                return new ItemStack(s.getItem(), 1, m);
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
                return new ItemStack(item, 1, parsed.meta());
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static String resolveDisplayName(String itemKey) {
        ItemStack stack = resolveStack(itemKey);
        if (!isEmpty(stack)) {
            try {
                return stack.getDisplayName();
            } catch (Throwable ignored) {
            }
        }
        return itemKey;
    }

    public static String normalizeQueryToItemKey(String rawQuery) {
        if (rawQuery == null || rawQuery.trim().isEmpty()) return "";
        String trimmed = rawQuery.trim();
        ItemStack stack = resolveStack(trimmed);
        if (!isEmpty(stack)) {
            String key = itemKey(stack);
            if (!key.isEmpty()) return key;
        }
        ParsedItemKey parsed = parseItemKey(trimmed);
        return parsed.hasExplicitMeta() ? parsed.registryName() + "@" + parsed.meta() : parsed.registryName();
    }

    public static String describeGregTechMetaItem(ItemStack stack) {
        if (!isGregTechMetaItem(stack)) return "";
        StringBuilder sb = new StringBuilder();
        sb.append("GT5 MetaItem (meta=").append(stack.getItemDamage()).append(")");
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
     * Inspects a 1.7.10 GregTech 5 / GTNH / BartWorks ore TileEntity (GT_TileEntity_Ores / TileEntityOres / BW)
     * by reading its TileEntity mMetaData field or NBT short tag "m", reconstructing the real ItemStack(block, 1, mMetaData),
     * and reading its real display name, stone/small-ore variant, and OreDictionary tags.
     */
    public static GtOreTileInfo inspectGregTechOreTile(TileEntity te, Block block) {
        if (te == null || block == null) return null;
        String cls = te.getClass().getName().toLowerCase(Locale.ROOT);
        String blockReg = registryNameOf(block).toLowerCase(Locale.ROOT);
        boolean isGtOre = cls.contains("tileentityores") || cls.contains("gt_tileentity_ores")
                || cls.contains("tileentitymetageneratedblock")
                || blockReg.contains("gt.blockores") || blockReg.contains("bw.blockores");
        if (!isGtOre) return null;

        int oreMeta = -1;
        Boolean isNatural = null;
        Object metaField = readField(te, "mMetaData");
        if (metaField instanceof Number) {
            oreMeta = ((Number) metaField).intValue() & 0xFFFF;
        }
        Object natField = readField(te, "mNatural");
        if (natField instanceof Boolean) {
            isNatural = (Boolean) natField;
        }
        // Fallback: read directly from TileEntity NBT tag ("m" = short ore meta, "n" = boolean natural)
        if (oreMeta <= 0) {
            try {
                NBTTagCompound tag = new NBTTagCompound();
                te.writeToNBT(tag);
                if (tag.hasKey("m")) {
                    oreMeta = tag.getShort("m") & 0xFFFF;
                }
                if (isNatural == null && tag.hasKey("n")) {
                    isNatural = Boolean.valueOf(tag.getBoolean("n"));
                }
            } catch (Throwable ignored) {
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
        String key = (reg.isEmpty() ? "gregtech:gt.blockores" : reg) + "@" + oreMeta;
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
        return lower.startsWith("gregtech:gt.metatool") || lower.contains("gt.metatool") || lower.contains("meta_tool");
    }

    /**
     * Safely indexes GregTech 5 / GTNH GT_Recipe.GT_Recipe_Map.sMappings via reflection.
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
                        // Skip GT5 programmed circuits (gt.integrated_circuit)
                        if (k.toLowerCase(Locale.ROOT).contains("integrated_circuit")) continue;
                        slots.add(new RecipeData.IngredientSlot(java.util.Collections.singletonList(k), Math.max(1L, in.stackSize), k));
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
