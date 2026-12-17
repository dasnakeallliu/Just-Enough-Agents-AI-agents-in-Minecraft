package com.justenoughagents.agent;

import com.justenoughagents.compat.GregTechMetaItemSupport;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import net.minecraftforge.oredict.OreDictionary;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Raycasts what the player is looking at in Minecraft 1.12.2 (block or entity) and builds structured context.
 */
public final class TargetInspector {
    public static final class TargetInfo {
        private final boolean isEntity;
        private final String registryId;
        private final String displayName;
        private final String modId;
        private final BlockPos blockPos;
        private final List<String> oreDictNames;
        private final String nbtSummary;
        private final ItemStack iconStack;

        public TargetInfo(boolean isEntity, String registryId, String displayName, String modId,
                          BlockPos blockPos, List<String> oreDictNames, String nbtSummary, ItemStack iconStack) {
            this.isEntity = isEntity;
            this.registryId = registryId;
            this.displayName = displayName;
            this.modId = modId;
            this.blockPos = blockPos;
            this.oreDictNames = oreDictNames == null ? Collections.<String>emptyList() : oreDictNames;
            this.nbtSummary = nbtSummary == null ? "" : nbtSummary;
            this.iconStack = iconStack == null ? ItemStack.EMPTY : iconStack;
        }

        public boolean isEntity() { return isEntity; }
        public String registryId() { return registryId; }
        public String displayName() { return displayName; }
        public String modId() { return modId; }
        public BlockPos blockPos() { return blockPos; }
        public List<String> oreDictNames() { return oreDictNames; }
        public String nbtSummary() { return nbtSummary; }
        public ItemStack iconStack() { return iconStack; }

        public String toShortSightSummary() {
            String name = (displayName != null && !displayName.trim().isEmpty()) ? displayName.trim() : "";
            String id = registryId != null ? registryId.trim() : "";
            if (isEntity) {
                if (!name.isEmpty()) {
                    return name;
                }
                if (id.indexOf(':') >= 0) {
                    return com.justenoughagents.client.gui.MarkdownRichText.formatFallbackEntityName(id);
                }
                return id;
            }
            if (name.isEmpty()) {
                name = id;
            }
            if (!id.isEmpty() && !id.equalsIgnoreCase(name)) {
                return name + " (" + id + ")";
            }
            return name;
        }

        public String toPromptContext() {
            StringBuilder sb = new StringBuilder();
            sb.append(isEntity ? "Entity: " : "Block: ").append(displayName)
                    .append(" (").append(registryId).append(", mod: ").append(modId).append(")");
            if (blockPos != null) {
                sb.append(" at [").append(blockPos.getX()).append(", ")
                        .append(blockPos.getY()).append(", ").append(blockPos.getZ()).append("]");
            }
            if (!oreDictNames.isEmpty()) {
                sb.append("\nOreDict: ").append(String.join(", ", oreDictNames));
            }
            if (!nbtSummary.isEmpty()) {
                sb.append("\nTileEntity/Entity NBT: ").append(nbtSummary);
            }
            return sb.toString();
        }
    }

    private TargetInspector() {
    }

    public static TargetInfo fromItemStack(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        ResourceLocation key = stack.getItem().getRegistryName();
        String id = GregTechMetaItemSupport.itemKey(stack);
        if (id.isEmpty()) id = key != null ? key.toString() : "unknown:item";
        String modId = key != null ? key.getNamespace() : "minecraft";
        List<String> ores = new ArrayList<String>();
        try {
            for (int oreId : OreDictionary.getOreIDs(stack)) {
                ores.add(OreDictionary.getOreName(oreId));
            }
        } catch (Throwable ignored) {
        }
        String gtMeta = GregTechMetaItemSupport.describeGregTechMetaItem(stack);
        String nbt = stack.hasTagCompound() ? trimNbt(stack.getTagCompound().toString()) : "";
        String combined = gtMeta.isEmpty() ? nbt : (nbt.isEmpty() ? gtMeta : gtMeta + " | " + nbt);
        return new TargetInfo(false, id, stack.getDisplayName(), modId, null, ores, combined, stack.copy());
    }

    public static TargetInfo inspectPlayerLook(EntityPlayer player, double reach, boolean includeNbt) {
        if (player == null || player.world == null) return null;
        World world = player.world;
        Vec3d eye = new Vec3d(player.posX, player.posY + player.getEyeHeight(), player.posZ);
        Vec3d look = player.getLook(1.0F);
        Vec3d end = eye.add(look.x * reach, look.y * reach, look.z * reach);

        // Check entity hit first
        AxisAlignedBB searchBox = player.getEntityBoundingBox()
                .expand(look.x * reach, look.y * reach, look.z * reach).grow(1.0D);
        Entity closestEntity = null;
        double closestDist = reach;
        for (Entity e : world.getEntitiesWithinAABBExcludingEntity(player, searchBox)) {
            if (!e.canBeCollidedWith()) continue;
            AxisAlignedBB bb = e.getEntityBoundingBox().grow(e.getCollisionBorderSize());
            RayTraceResult hit = bb.calculateIntercept(eye, end);
            if (hit != null) {
                double d = eye.distanceTo(hit.hitVec);
                if (d < closestDist) {
                    closestDist = d;
                    closestEntity = e;
                }
            }
        }
        if (closestEntity != null) {
            String name = closestEntity.getDisplayName().getUnformattedText();
            String nbt = "";
            if (includeNbt) {
                try {
                    NBTTagCompound tag = new NBTTagCompound();
                    closestEntity.writeToNBT(tag);
                    nbt = trimNbt(tag.toString());
                } catch (Throwable ignored) {
                }
            }
            return new TargetInfo(true, closestEntity.getClass().getSimpleName(), name, "entity",
                    closestEntity.getPosition(), Collections.<String>emptyList(), nbt, ItemStack.EMPTY);
        }

        // Block raytrace
        RayTraceResult blockHit = world.rayTraceBlocks(eye, end, false, false, false);
        if (blockHit == null || blockHit.typeOfHit != RayTraceResult.Type.BLOCK) return null;
        BlockPos pos = blockHit.getBlockPos();
        IBlockState state = world.getBlockState(pos);
        ResourceLocation key = state.getBlock().getRegistryName();
        String id = key != null ? key.toString() : "unknown:block";
        String modId = key != null ? key.getNamespace() : "minecraft";
        ItemStack icon = new ItemStack(state.getBlock(), 1, state.getBlock().getMetaFromState(state));
        String displayName = !icon.isEmpty() ? icon.getDisplayName() : state.getBlock().getLocalizedName();

        List<String> ores = new ArrayList<String>();
        if (!icon.isEmpty()) {
            try {
                for (int oreId : OreDictionary.getOreIDs(icon)) {
                    ores.add(OreDictionary.getOreName(oreId));
                }
            } catch (Throwable ignored) {
            }
        }

        String nbt = "";
        TileEntity te = world.getTileEntity(pos);
        if (te != null) {
            GregTechMetaItemSupport.MetaTileEntityInfo mte = GregTechMetaItemSupport.inspectMetaTileEntity(te);
            if (mte != null) {
                if (!mte.iconStack().isEmpty()) {
                    icon = mte.iconStack();
                    String mteKey = GregTechMetaItemSupport.itemKey(icon);
                    if (!mteKey.isEmpty()) id = mteKey;
                } else {
                    id = mte.metaTileId();
                }
                displayName = mte.displayName();
                nbt = mte.extraSummary();
            }
            if (includeNbt) {
                try {
                    NBTTagCompound tag = new NBTTagCompound();
                    te.writeToNBT(tag);
                    String rawTag = trimNbt(tag.toString());
                    nbt = nbt.isEmpty() ? rawTag : (nbt + " | " + rawTag);
                } catch (Throwable ignored) {
                }
            }
        }
        return new TargetInfo(false, id, displayName, modId, pos, ores, nbt, icon);
    }

    public static boolean isLikelyMultiblockCore(TargetInfo target) {
        return isLikelyMultiblockCore(target, null);
    }

    public static boolean isLikelyMultiblockCore(TargetInfo target, World world) {
        if (target == null || target.isEntity()) return false;
        // 1. Live TileEntity check (GregTech MultiblockControllerBase / IE / Modular Machinery / etc.)
        if (world != null && target.blockPos() != null) {
            try {
                TileEntity te = world.getTileEntity(target.blockPos());
                if (te != null) {
                    GregTechMetaItemSupport.MetaTileEntityInfo mte = GregTechMetaItemSupport.inspectMetaTileEntity(te);
                    if (mte != null && mte.structureFormed() != null) {
                        return true;
                    }
                    String teCls = te.getClass().getName().toLowerCase();
                    if (teCls.contains("multiblock") || teCls.contains("controller") || teCls.contains("master")) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        // 2. Check registryId + displayName + nbtSummary (handles gregtech:machine@1000 whose real name is in displayName/nbtSummary!)
        String combined = ((target.registryId() != null ? target.registryId() : "") + " "
                + (target.displayName() != null ? target.displayName() : "") + " "
                + (target.nbtSummary() != null ? target.nbtSummary() : "")).toLowerCase();
        String[] tokens = {
                "multiblock", "isstructureformed", "structureformed", "controller",
                "blast_furnace", "blast furnace", "electric_blast_furnace", "primitive_blast_furnace",
                "vacuum_freezer", "vacuum freezer", "distillation", "pyrolyse", "coke_oven", "coke oven",
                "cleanroom", "assembly_line", "assembly line", "multi_smelter", "multi smelter",
                "cracking", "cracker", "implosion", "processing_array", "processing array",
                "large_", "large ", "drilling_rig", "drilling rig", "void_miner", "void miner", "ore_miner",
                "smeltery", "foundry", "fission", "fusion", "turbine", "reactor", "evaporation",
                "altar", "arc_furnace", "arc furnace", "excavator", "crusher", "diesel_generator",
                "boiler", "beacon", "modularmachinery", "modular_machinery", "squeezer", "fermenter",
                "refinery", "metal_press", "mixer", "tank_valve", "infusion"
        };
        for (String tok : tokens) {
            if (combined.contains(tok)) return true;
        }
        return false;
    }

    public static boolean isFunctionalOrMachineBlock(TargetInfo target, World world) {
        if (target == null || target.isEntity() || target.blockPos() == null || world == null) return false;
        if (isLikelyMultiblockCore(target)) return true;
        if (world.getTileEntity(target.blockPos()) != null) return true;
        IBlockState state = world.getBlockState(target.blockPos());
        if (state.canProvidePower() || state.hasComparatorInputOverride()) return true;
        String id = target.registryId() != null ? target.registryId().toLowerCase() : "";
        String[] tokens = {
                "piston", "redstone", "repeater", "comparator", "observer", "dispenser", "dropper",
                "hopper", "lever", "button", "crafting_table", "anvil", "furnace", "brewing",
                "pipe", "cable", "conduit", "duct", "machine", "generator", "reactor", "turbine",
                "controller", "terminal", "altar", "spawner"
        };
        for (String tok : tokens) {
            if (id.contains(tok)) return true;
        }
        return false;
    }

    private static String trimNbt(String s) {
        if (s == null) return "";
        return s.length() > 600 ? s.substring(0, 600) + "..." : s;
    }
}
