package com.justenoughagents.compat;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.oredict.OreDictionary;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Reflection-safe support for GregTech 1.12.2 (GTCE / GTCEu) MetaItems, MetaPrefixItems,
 * MetaTileEntities, and metadata-qualified item keys (modid:name@meta) in pure Java 8.
 * Zero hard dependency on GregTech — safely no-ops when GregTech is not installed.
 */
public final class GregTechMetaItemSupport {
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
     * Returns true if the given ItemStack is a GregTech MetaItem / MaterialItem / ToolMetaItem.
     */
    public static boolean isGregTechMetaItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        Item item = stack.getItem();
        if (item == null) return false;
        String cls = item.getClass().getName();
        if (cls.startsWith("gregtech.") || cls.startsWith("gregicality.") || cls.startsWith("gtqt.")) {
            return true;
        }
        ResourceLocation reg = item.getRegistryName();
        return reg != null && ("gregtech".equals(reg.getNamespace())
                || reg.getPath().startsWith("meta_")
                || reg.getPath().contains("metaitem"));
    }

    /**
     * Canonical metadata-aware item key for 1.12.2:
     * - Returns "modid:name@meta" when the item has subtypes, is a GregTech MetaItem, or has non-zero non-damage metadata.
     * - Returns "modid:name" for plain meta-0 items or wildcard ingredients (meta == 32767).
     */
    public static String itemKey(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "";
        Item item = stack.getItem();
        ResourceLocation key = item.getRegistryName();
        if (key == null) return "";
        int meta = stack.getMetadata();
        if (meta == OreDictionary.WILDCARD_VALUE || meta < 0) {
            return key.toString();
        }
        boolean isGt = isGregTechMetaItem(stack);
        boolean useMeta = isGt || item.getHasSubtypes() || (meta > 0 && !item.isDamageable());
        if (useMeta && (meta > 0 || isGt)) {
            return key.toString() + "@" + meta;
        }
        return key.toString();
    }

    /**
     * Parses "modid:name@meta", "modid:name:meta", or plain "modid:name" into registry name + metadata.
     */
    public static ParsedItemKey parseItemKey(String rawKey) {
        if (rawKey == null) return new ParsedItemKey("", 0, false);
        String s = rawKey.trim();
        if (s.isEmpty()) return new ParsedItemKey("", 0, false);
        int at = s.lastIndexOf('@');
        if (at > 0 && at < s.length() - 1) {
            String metaStr = s.substring(at + 1).trim();
            try {
                int m = Integer.parseInt(metaStr);
                return new ParsedItemKey(s.substring(0, at).trim(), Math.max(0, m), true);
            } catch (NumberFormatException ignored) {
            }
        }
        // Also support CraftTweaker-style "modid:name:meta" (3 colon-separated parts)
        int firstColon = s.indexOf(':');
        int lastColon = s.lastIndexOf(':');
        if (firstColon > 0 && lastColon > firstColon && lastColon < s.length() - 1) {
            String maybeMeta = s.substring(lastColon + 1).trim();
            try {
                int m = Integer.parseInt(maybeMeta);
                return new ParsedItemKey(s.substring(0, lastColon).trim(), Math.max(0, m), true);
            } catch (NumberFormatException ignored) {
            }
        }
        if (!s.contains(":")) {
            s = "minecraft:" + s;
        }
        return new ParsedItemKey(s, 0, false);
    }

    /**
     * Resolves an ItemStack from a metadata-aware key ("gregtech:meta_item_1@127") or OreDict name ("plateSteel").
     */
    public static ItemStack resolveStack(String keyOrOre) {
        if (keyOrOre == null || keyOrOre.trim().isEmpty()) return ItemStack.EMPTY;
        String trimmed = keyOrOre.trim();
        // If no colon, try OreDictionary first (e.g. "plateSteel", "circuitLv", "ingotBronze")
        if (!trimmed.contains(":") && !trimmed.contains("@")) {
            try {
                if (OreDictionary.doesOreNameExist(trimmed)) {
                    List<ItemStack> ores = OreDictionary.getOres(trimmed);
                    if (ores != null && !ores.isEmpty()) {
                        for (ItemStack s : ores) {
                            if (s != null && !s.isEmpty()) {
                                int m = s.getMetadata() == OreDictionary.WILDCARD_VALUE ? 0 : s.getMetadata();
                                return new ItemStack(s.getItem(), 1, m);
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
                return new ItemStack(item, 1, parsed.meta());
            }
        } catch (Throwable ignored) {
        }
        return ItemStack.EMPTY;
    }

    /**
     * Resolves a user-friendly display name for a metadata-aware key (e.g. "gregtech:meta_item_1@127" -> "LV Electric Motor").
     */
    public static String resolveDisplayName(String itemKey) {
        ItemStack stack = resolveStack(itemKey);
        if (!stack.isEmpty()) {
            try {
                return stack.getDisplayName();
            } catch (Throwable ignored) {
            }
        }
        return itemKey;
    }

    /**
     * Resolves an input string (which may be an OreDict name like "plateSteel" or a CraftTweaker "mod:item:meta")
     * into a canonical itemKey ("gregtech:meta_plate@324").
     */
    public static String normalizeQueryToItemKey(String rawQuery) {
        if (rawQuery == null || rawQuery.trim().isEmpty()) return "";
        String trimmed = rawQuery.trim();
        ItemStack stack = resolveStack(trimmed);
        if (!stack.isEmpty()) {
            String key = itemKey(stack);
            if (!key.isEmpty()) return key;
        }
        ParsedItemKey parsed = parseItemKey(trimmed);
        if (parsed.hasExplicitMeta()) {
            return parsed.registryName() + "@" + parsed.meta();
        }
        return parsed.registryName();
    }

    /**
     * Inspects a GregTech MetaItem / MetaPrefixItem via safe reflection and returns a concise summary
     * of its unlocalized MetaValueItem name, OrePrefix, Material, and chemical formula.
     */
    public static String describeGregTechMetaItem(ItemStack stack) {
        if (!isGregTechMetaItem(stack)) return "";
        Item item = stack.getItem();
        StringBuilder sb = new StringBuilder();
        sb.append("GregTech MetaItem (meta=").append(stack.getMetadata()).append(")");
        try {
            // 1. GTCE / GTCEu MetaItem#getItem(ItemStack) -> MetaValueItem
            Method getItem = findMethod(item.getClass(), "getItem", ItemStack.class);
            if (getItem != null) {
                Object mvi = getItem.invoke(item, stack);
                if (mvi != null) {
                    Object unloc = invokeNoArg(mvi, "getUnlocalizedName");
                    if (unloc == null) unloc = readField(mvi, "unlocalizedName");
                    if (unloc != null) sb.append(", name=").append(unloc);
                }
            }
            // 2. GTCE / GTCEu OreDict / Material Prefix (OreDictUnifier.getPrefix / getMaterial or MetaPrefixItem)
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
                // Fallback via gregtech.api.unification.OreDictUnifier.get(ItemStack)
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
     * Returns exact MetaTileEntity ID, localized name, stack icon, and multiblock structure status.
     */
    public static MetaTileEntityInfo inspectMetaTileEntity(TileEntity te) {
        if (te == null) return null;
        String cls = te.getClass().getName();
        if (!cls.contains("gregtech") && !cls.contains("MetaTileEntity")) return null;
        try {
            Object mte = invokeNoArg(te, "getMetaTileEntity");
            if (mte == null) return null;
            Object idObj = readField(mte, "metaTileEntityId");
            if (idObj == null) idObj = invokeNoArg(mte, "getMetaName");
            String mteId = idObj != null ? idObj.toString() : "gregtech:machine";

            ItemStack icon = ItemStack.EMPTY;
            Object stackObj = invokeNoArg(mte, "getStackForm");
            if (stackObj instanceof ItemStack) {
                icon = (ItemStack) stackObj;
            }
            String displayName = !icon.isEmpty() ? icon.getDisplayName() : mteId;

            Boolean formed = null;
            Method isFormed = findMethod(mte.getClass(), "isStructureFormed");
            if (isFormed != null) {
                Object res = isFormed.invoke(mte);
                if (res instanceof Boolean) formed = (Boolean) res;
            }

            StringBuilder extra = new StringBuilder("GT MetaTileEntity: ").append(mteId);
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
     * Returns true if a GregTech MetaItem / ToolMetaItem is a reusable crafting tool (hammer, wrench, file, saw, etc.).
     */
    public static boolean isGregTechCraftingTool(String itemKey) {
        if (itemKey == null) return false;
        String lower = itemKey.toLowerCase(Locale.ROOT);
        if (lower.startsWith("gregtech:meta_tool") || lower.contains("gt_tool")) return true;
        return false;
    }

    /**
     * Attempts to extract GregTech machine recipes (Assembler, Wiremill, Bender, Lathe, EBF, etc.)
     * via safe reflection over gregtech.api.recipes.RecipeMap.getRecipeMaps().
     * Caps total indexed recipes to prevent memory/startup spikes in huge packs.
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
                // Skip pure recycling/macerator/arc-furnace disassemblers so crafting trees don't pick recycling loops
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
                        // Skip non-consumed inputs (programmed circuits, molds, lenses)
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
