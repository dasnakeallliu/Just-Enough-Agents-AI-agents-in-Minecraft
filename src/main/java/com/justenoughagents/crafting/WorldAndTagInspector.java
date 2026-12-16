package com.justenoughagents.crafting;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.placement.CountPlacement;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.RarityFilter;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.tags.ITag;
import net.minecraftforge.registries.tags.ITagManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Inspects live Minecraft 1.20.1 Forge Ore Dictionary (Item/Block Tags) and
 * World Generation registries (PlacedFeature ore Y-levels, vein size, chunk frequency, biomes, structures).
 */
public final class WorldAndTagInspector {
    private WorldAndTagInspector() {
    }

    /**
     * Queries Ore Dictionary / Forge Tags by either an exact item/block ID (e.g. 'minecraft:iron_ingot')
     * OR a tag keyword (e.g. 'forge:ores/osmium', 'ingots/steel', 'planks').
     */
    public static String inspectOreDictionary(String query, int limit) {
        if (query == null || query.isBlank()) {
            return "Error: query is required (e.g. 'minecraft:iron_ingot', 'forge:ores/uranium', or 'ingots/steel').";
        }
        String q = query.trim();
        if (q.startsWith("#")) q = q.substring(1);
        String qLower = q.toLowerCase(Locale.ROOT);
        int maxResults = Math.max(1, Math.min(limit, 30));

        StringBuilder sb = new StringBuilder();

        // 1. Check if query is an exact item ID -> list all its tags + OreDict equivalents
        ResourceLocation exactRl = ResourceLocation.tryParse(qLower);
        if (exactRl != null && ForgeRegistries.ITEMS.containsKey(exactRl)) {
            Item item = ForgeRegistries.ITEMS.getValue(exactRl);
            ITagManager<Item> itemTags = ForgeRegistries.ITEMS.tags();
            if (item != null && itemTags != null) {
                List<TagKey<Item>> tags = itemTags.getReverseTag(item)
                        .map(rt -> rt.getTagKeys().toList())
                        .orElse(List.of());
                sb.append("Item ").append(exactRl).append(" belongs to ").append(tags.size()).append(" tag(s):\n");
                for (TagKey<Item> tk : tags) {
                    sb.append(" - #").append(tk.location());
                    ITag<Item> tag = itemTags.getTag(tk);
                    if (tk.location().getNamespace().equals("forge") && tag.size() > 1) {
                        List<String> equiv = new ArrayList<>();
                        for (Item other : tag) {
                            ResourceLocation ok = ForgeRegistries.ITEMS.getKey(other);
                            if (ok != null && equiv.size() < 8) equiv.add(ok.toString());
                        }
                        sb.append(" -> OreDict equivalents: ").append(String.join(", ", equiv));
                        if (tag.size() > 8) sb.append(" (+").append(tag.size() - 8).append(" more)");
                    }
                    sb.append("\n");
                }
            }
        }

        // 2. Search Item tags by keyword
        ITagManager<Item> itemTags = ForgeRegistries.ITEMS.tags();
        if (itemTags != null) {
            List<String> matchedItemTags = new ArrayList<>();
            for (TagKey<Item> tk : itemTags.getTagNames().toList()) {
                String tagId = tk.location().toString();
                if (tagId.toLowerCase(Locale.ROOT).contains(qLower)) {
                    ITag<Item> tag = itemTags.getTag(tk);
                    List<String> members = new ArrayList<>();
                    for (Item member : tag) {
                        ResourceLocation mk = ForgeRegistries.ITEMS.getKey(member);
                        if (mk != null && members.size() < 10) members.add(mk.toString());
                    }
                    String suffix = tag.size() > 10 ? " (+" + (tag.size() - 10) + " more)" : "";
                    matchedItemTags.add(" - #" + tagId + " [" + tag.size() + " items]: " + String.join(", ", members) + suffix);
                    if (matchedItemTags.size() >= maxResults) break;
                }
            }
            if (!matchedItemTags.isEmpty()) {
                if (!sb.isEmpty()) sb.append("\n");
                sb.append("Matching Item Tags (Ore Dictionary):\n").append(String.join("\n", matchedItemTags)).append("\n");
            }
        }

        // 3. Search Block tags by keyword (useful for ores & mineable tool tags)
        ITagManager<Block> blockTags = ForgeRegistries.BLOCKS.tags();
        if (blockTags != null && sb.length() < 3200) {
            List<String> matchedBlockTags = new ArrayList<>();
            for (TagKey<Block> tk : blockTags.getTagNames().toList()) {
                String tagId = tk.location().toString();
                if (tagId.toLowerCase(Locale.ROOT).contains(qLower)) {
                    ITag<Block> tag = blockTags.getTag(tk);
                    List<String> members = new ArrayList<>();
                    for (Block member : tag) {
                        ResourceLocation mk = ForgeRegistries.BLOCKS.getKey(member);
                        if (mk != null && members.size() < 8) members.add(mk.toString());
                    }
                    String suffix = tag.size() > 8 ? " (+" + (tag.size() - 8) + " more)" : "";
                    matchedBlockTags.add(" - #" + tagId + " [" + tag.size() + " blocks]: " + String.join(", ", members) + suffix);
                    if (matchedBlockTags.size() >= Math.min(maxResults, 12)) break;
                }
            }
            if (!matchedBlockTags.isEmpty()) {
                if (!sb.isEmpty()) sb.append("\n");
                sb.append("Matching Block Tags:\n").append(String.join("\n", matchedBlockTags)).append("\n");
            }
        }

        return sb.isEmpty() ? "No Ore Dictionary / Forge tags matched '" + query + "'." : sb.toString();
    }

    /**
     * Queries live RegistryAccess world generation data: PlacedFeature ore Y-levels, vein size,
     * chunk frequency, spawning biomes, and matching Structures.
     */
    public static String inspectWorldgen(RegistryAccess registryAccess, String query, int limit) {
        if (registryAccess == null) {
            return "Error: Worldgen RegistryAccess is not available outside a loaded world.";
        }
        if (query == null || query.isBlank()) {
            return "Error: query is required (e.g. 'diamond', 'osmium', 'uranium', 'ancient_debris', 'village').";
        }

        String qLower = query.trim().toLowerCase(Locale.ROOT);
        int maxResults = Math.max(1, Math.min(limit, 15));
        StringBuilder sb = new StringBuilder();

        // Build reverse map: PlacedFeature ID -> list of Biome IDs that include it
        Map<ResourceLocation, List<String>> featureToBiomes = new LinkedHashMap<>();
        Optional<Registry<Biome>> biomeRegOpt = registryAccess.registry(Registries.BIOME);
        if (biomeRegOpt.isPresent()) {
            Registry<Biome> biomeReg = biomeRegOpt.get();
            for (Map.Entry<ResourceKey<Biome>, Biome> entry : biomeReg.entrySet()) {
                String biomeId = entry.getKey().location().toString();
                for (HolderSet<PlacedFeature> step : entry.getValue().getGenerationSettings().features()) {
                    for (Holder<PlacedFeature> holder : step) {
                        holder.unwrapKey().ifPresent(fk ->
                                featureToBiomes.computeIfAbsent(fk.location(), k -> new ArrayList<>()).add(biomeId)
                        );
                    }
                }
            }
        }

        // 1. Inspect PlacedFeatures (ores, vegetation, lakes, modded worldgen)
        Optional<Registry<PlacedFeature>> placedRegOpt = registryAccess.registry(Registries.PLACED_FEATURE);
        if (placedRegOpt.isPresent()) {
            Registry<PlacedFeature> placedReg = placedRegOpt.get();
            List<String> featureLines = new ArrayList<>();

            for (Map.Entry<ResourceKey<PlacedFeature>, PlacedFeature> entry : placedReg.entrySet()) {
                if (featureLines.size() >= maxResults) break;
                ResourceLocation featureId = entry.getKey().location();
                PlacedFeature pf = entry.getValue();
                ConfiguredFeature<?, ?> cf = pf.feature().value();
                FeatureConfiguration config = cf.config();

                boolean nameMatches = featureId.toString().toLowerCase(Locale.ROOT).contains(qLower);
                Set<String> oreBlocks = new LinkedHashSet<>();
                int veinSize = -1;

                if (config instanceof OreConfiguration oreCfg) {
                    veinSize = oreCfg.size;
                    for (OreConfiguration.TargetBlockState tbs : oreCfg.targetStates) {
                        ResourceLocation blkKey = ForgeRegistries.BLOCKS.getKey(tbs.state.getBlock());
                        if (blkKey != null) {
                            oreBlocks.add(blkKey.toString());
                            if (blkKey.toString().toLowerCase(Locale.ROOT).contains(qLower)) {
                                nameMatches = true;
                            }
                        }
                    }
                }

                if (!nameMatches) continue;

                StringBuilder line = new StringBuilder();
                line.append(" - Feature: ").append(featureId);
                if (!oreBlocks.isEmpty()) {
                    line.append("\n   Blocks: ").append(String.join(", ", oreBlocks));
                    if (veinSize > 0) line.append(" | Max Vein Size: ").append(veinSize);
                }

                // Extract height range & chunk count/rarity from placement modifiers
                List<String> placementDetails = new ArrayList<>();
                for (PlacementModifier mod : pf.placement()) {
                    if (mod instanceof HeightRangePlacement hrp) {
                        placementDetails.add("Height: " + describeModifier(hrp));
                    } else if (mod instanceof CountPlacement cp) {
                        placementDetails.add("Count/Chunk: " + describeModifier(cp));
                    } else if (mod instanceof RarityFilter rf) {
                        placementDetails.add("Rarity: " + describeModifier(rf));
                    }
                }
                if (!placementDetails.isEmpty()) {
                    line.append("\n   Placement: ").append(String.join(" | ", placementDetails));
                }

                List<String> biomes = featureToBiomes.getOrDefault(featureId, List.of());
                if (!biomes.isEmpty()) {
                    int totalBiomes = biomes.size();
                    if (totalBiomes > 20) {
                        line.append("\n   Biomes: ").append(totalBiomes).append(" biomes (e.g. ")
                                .append(String.join(", ", biomes.subList(0, 5))).append(", ...)");
                    } else {
                        line.append("\n   Biomes (").append(totalBiomes).append("): ")
                                .append(String.join(", ", biomes.subList(0, Math.min(totalBiomes, 8))));
                        if (totalBiomes > 8) line.append(", ...");
                    }
                }
                featureLines.add(line.toString());
            }

            if (!featureLines.isEmpty()) {
                sb.append("Worldgen PlacedFeatures matching '").append(query).append("':\n")
                        .append(String.join("\n", featureLines)).append("\n");
            }
        }

        // 2. Inspect Structures (villages, fortresses, modded dungeons)
        Optional<Registry<Structure>> structRegOpt = registryAccess.registry(Registries.STRUCTURE);
        if (structRegOpt.isPresent()) {
            List<String> structLines = new ArrayList<>();
            for (Map.Entry<ResourceKey<Structure>, Structure> entry : structRegOpt.get().entrySet()) {
                if (structLines.size() >= 10) break;
                ResourceLocation sid = entry.getKey().location();
                if (!sid.toString().toLowerCase(Locale.ROOT).contains(qLower)) continue;

                List<String> biomes = new ArrayList<>();
                for (Holder<Biome> bh : entry.getValue().biomes()) {
                    bh.unwrapKey().ifPresent(bk -> {
                        if (biomes.size() < 6) biomes.add(bk.location().toString());
                    });
                }
                String biomeStr = biomes.isEmpty() ? "various" : String.join(", ", biomes);
                structLines.add(" - Structure: " + sid + " (step: " + entry.getValue().step().getName() + ", biomes: " + biomeStr + ")");
            }
            if (!structLines.isEmpty()) {
                if (!sb.isEmpty()) sb.append("\n");
                sb.append("Structures matching '").append(query).append("':\n")
                        .append(String.join("\n", structLines)).append("\n");
            }
        }

        if (sb.isEmpty()) {
            return "No worldgen PlacedFeatures or Structures matched '" + query
                    + "'. (Note: On remote multiplayer servers, full PlacedFeature registries may only be present on the server side.)";
        }
        return sb.toString();
    }

    private static String describeModifier(PlacementModifier mod) {
        // Use clean field reflection on HeightRangePlacement / CountPlacement / RarityFilter
        try {
            for (var field : mod.getClass().getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true);
                Object val = field.get(mod);
                if (val != null) {
                    return val.toString();
                }
            }
        } catch (Throwable ignored) {
        }
        return mod.getClass().getSimpleName();
    }
}
