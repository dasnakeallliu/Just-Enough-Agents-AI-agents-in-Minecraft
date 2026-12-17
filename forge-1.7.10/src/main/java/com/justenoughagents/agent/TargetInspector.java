package com.justenoughagents.agent;

import com.justenoughagents.compat.GregTech5MetaItemSupport;
import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;
import net.minecraftforge.oredict.OreDictionary;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Raycasts what the player is looking at in Minecraft 1.7.10 (block or entity) using
 * Vec3 + MovingObjectPosition + GregTech 5 MetaItem/MetaTileEntity inspection (pure Java 8).
 */
public final class TargetInspector {
    public static final class TargetInfo {
        private final boolean isEntity;
        private final String registryId;
        private final String displayName;
        private final String modId;
        private final boolean hasPos;
        private final int blockX, blockY, blockZ;
        private final List<String> oreDictNames;
        private final String nbtSummary;
        private final ItemStack iconStack;

        public TargetInfo(boolean isEntity, String registryId, String displayName, String modId,
                          boolean hasPos, int bx, int by, int bz,
                          List<String> oreDictNames, String nbtSummary, ItemStack iconStack) {
            this.isEntity = isEntity;
            this.registryId = registryId;
            this.displayName = displayName;
            this.modId = modId;
            this.hasPos = hasPos;
            this.blockX = bx;
            this.blockY = by;
            this.blockZ = bz;
            this.oreDictNames = oreDictNames == null ? Collections.<String>emptyList() : oreDictNames;
            this.nbtSummary = nbtSummary == null ? "" : nbtSummary;
            this.iconStack = iconStack;
        }

        public boolean isEntity() { return isEntity; }
        public String registryId() { return registryId; }
        public String displayName() { return displayName; }
        public String modId() { return modId; }
        public boolean hasPos() { return hasPos; }
        public int blockX() { return blockX; }
        public int blockY() { return blockY; }
        public int blockZ() { return blockZ; }
        public List<String> oreDictNames() { return oreDictNames; }
        public String nbtSummary() { return nbtSummary; }
        public ItemStack iconStack() { return iconStack; }

        /**
         * Short, player-friendly 1-line summary for Sight HUD and user chat bubbles.
         * Deep NBT & OreDict details remain in {@link #toPromptContext()} (used by inspect_target).
         */
        public String toShortSummary() {
            StringBuilder sb = new StringBuilder();
            sb.append(isEntity ? "Entity: " : (hasPos ? "Block: " : "Item: "))
                    .append(displayName != null && !displayName.isEmpty() ? displayName : registryId);
            if (!isEntity && registryId != null && !registryId.isEmpty()) {
                sb.append(" (").append(registryId);
                if (modId != null && !modId.isEmpty() && !"entity".equals(modId)) {
                    sb.append(", ").append(modId);
                }
                sb.append(")");
            }
            if (hasPos) {
                sb.append(" @ [").append(blockX).append(", ").append(blockY).append(", ").append(blockZ).append("]");
            }
            return sb.toString();
        }

        public String toPromptContext() {
            StringBuilder sb = new StringBuilder();
            sb.append(isEntity ? "Entity: " : "Block: ").append(displayName)
                    .append(" (").append(registryId).append(", mod: ").append(modId).append(")");
            if (hasPos) {
                sb.append(" at [").append(blockX).append(", ").append(blockY).append(", ").append(blockZ).append("]");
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
        if (GregTech5MetaItemSupport.isEmpty(stack)) return null;
        String id = GregTech5MetaItemSupport.itemKey(stack);
        if (id.isEmpty()) id = "unknown:item";
        String modId = GregTech5MetaItemSupport.modIdOf(id);
        List<String> ores = new ArrayList<String>();
        try {
            for (int oreId : OreDictionary.getOreIDs(stack)) {
                ores.add(OreDictionary.getOreName(oreId));
            }
        } catch (Throwable ignored) {
        }
        String gtMeta = GregTech5MetaItemSupport.describeGregTechMetaItem(stack);
        String nbt = stack.hasTagCompound() ? trimNbt(stack.getTagCompound().toString()) : "";
        String combined = gtMeta.isEmpty() ? nbt : (nbt.isEmpty() ? gtMeta : gtMeta + " | " + nbt);
        return new TargetInfo(false, id, stack.getDisplayName(), modId, false, 0, 0, 0, ores, combined, stack.copy());
    }

    @SuppressWarnings("unchecked")
    public static TargetInfo inspectPlayerLook(EntityPlayer player, double reach, boolean includeNbt) {
        if (player == null || player.worldObj == null) return null;
        World world = player.worldObj;
        Vec3 eye = Vec3.createVectorHelper(player.posX, player.posY + player.getEyeHeight(), player.posZ);
        Vec3 look = player.getLook(1.0F);
        Vec3 end = eye.addVector(look.xCoord * reach, look.yCoord * reach, look.zCoord * reach);

        // Check entity hit first
        AxisAlignedBB searchBox = player.boundingBox
                .addCoord(look.xCoord * reach, look.yCoord * reach, look.zCoord * reach).expand(1.0D, 1.0D, 1.0D);
        List<Entity> entities = world.getEntitiesWithinAABBExcludingEntity(player, searchBox);
        Entity closestEntity = null;
        double closestDist = reach;
        for (Entity e : entities) {
            if (!e.canBeCollidedWith()) continue;
            float border = e.getCollisionBorderSize();
            AxisAlignedBB bb = e.boundingBox.expand(border, border, border);
            MovingObjectPosition hit = bb.calculateIntercept(eye, end);
            if (hit != null) {
                double d = eye.distanceTo(hit.hitVec);
                if (d < closestDist) {
                    closestDist = d;
                    closestEntity = e;
                }
            }
        }
        if (closestEntity != null) {
            String name = closestEntity.getCommandSenderName();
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
                    true, (int) Math.floor(closestEntity.posX), (int) Math.floor(closestEntity.posY), (int) Math.floor(closestEntity.posZ),
                    Collections.<String>emptyList(), nbt, null);
        }

        // Block raytrace
        MovingObjectPosition blockHit = world.rayTraceBlocks(eye, end, false);
        if (blockHit == null || blockHit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) return null;
        int bx = blockHit.blockX, by = blockHit.blockY, bz = blockHit.blockZ;
        Block block = world.getBlock(bx, by, bz);
        if (block == null) return null;
        int meta = world.getBlockMetadata(bx, by, bz);
        String reg = GregTech5MetaItemSupport.registryNameOf(block);
        String id = reg.isEmpty() ? "unknown:block" : (meta > 0 ? reg + "@" + meta : reg);
        String modId = GregTech5MetaItemSupport.modIdOf(reg);
        ItemStack icon = null;
        try {
            icon = new ItemStack(block, 1, meta);
            if (GregTech5MetaItemSupport.isEmpty(icon)) icon = null;
        } catch (Throwable ignored) {
        }
        String displayName = icon != null ? icon.getDisplayName() : block.getLocalizedName();

        List<String> ores = new ArrayList<String>();
        if (icon != null) {
            try {
                for (int oreId : OreDictionary.getOreIDs(icon)) {
                    ores.add(OreDictionary.getOreName(oreId));
                }
            } catch (Throwable ignored) {
            }
        }

        String nbt = "";
        TileEntity te = world.getTileEntity(bx, by, bz);
        if (te != null) {
            // 1. Check GregTech 5 / GTNH / BartWorks Ore TileEntity (mMetaData / NBT "m")
            GregTech5MetaItemSupport.GtOreTileInfo gtOre = GregTech5MetaItemSupport.inspectGregTechOreTile(te, block);
            if (gtOre != null) {
                id = gtOre.itemKey();
                displayName = gtOre.displayName();
                if (!GregTech5MetaItemSupport.isEmpty(gtOre.iconStack())) {
                    icon = gtOre.iconStack();
                }
                for (String tag : gtOre.oreDictTags()) {
                    if (!ores.contains(tag)) ores.add(tag);
                }
                nbt = gtOre.extraSummary();
            } else {
                // 2. Check GregTech 5 MetaTileEntity (machines & multiblocks)
                GregTech5MetaItemSupport.MetaTileEntityInfo mte = GregTech5MetaItemSupport.inspectMetaTileEntity(te);
                if (mte != null) {
                    if (!GregTech5MetaItemSupport.isEmpty(mte.iconStack())) {
                        icon = mte.iconStack();
                        String mteKey = GregTech5MetaItemSupport.itemKey(icon);
                        if (!mteKey.isEmpty()) id = mteKey;
                    } else {
                        id = mte.metaTileId();
                    }
                    displayName = mte.displayName();
                    nbt = mte.extraSummary();
                }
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
        return new TargetInfo(false, id, displayName, modId, true, bx, by, bz, ores, nbt, icon);
    }

    public static boolean isLikelyMultiblockCore(TargetInfo target) {
        return isLikelyMultiblockCore(target, null);
    }

    public static boolean isLikelyMultiblockCore(TargetInfo target, World world) {
        if (target == null || target.isEntity()) return false;
        if (world != null && target.hasPos()) {
            try {
                TileEntity te = world.getTileEntity(target.blockX(), target.blockY(), target.blockZ());
                if (te != null) {
                    GregTech5MetaItemSupport.MetaTileEntityInfo mte = GregTech5MetaItemSupport.inspectMetaTileEntity(te);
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
        String combined = ((target.registryId() != null ? target.registryId() : "") + " "
                + (target.displayName() != null ? target.displayName() : "") + " "
                + (target.nbtSummary() != null ? target.nbtSummary() : "")).toLowerCase();
        String[] tokens = {
                "multiblock", "controller", "blast_furnace", "blast furnace", "electric blast",
                "vacuum freezer", "distillation", "pyrolyse", "coke oven", "cleanroom",
                "assembly line", "multi smelter", "cracking", "implosion", "processing array",
                "large ", "drilling rig", "ore miner", "smeltery", "foundry", "fission",
                "fusion", "turbine", "reactor", "evaporation", "altar", "arc furnace",
                "excavator", "crusher", "diesel generator", "boiler", "beacon", "infusion"
        };
        for (String tok : tokens) {
            if (combined.contains(tok)) return true;
        }
        return false;
    }

    public static boolean isFunctionalOrMachineBlock(TargetInfo target, World world) {
        if (target == null || target.isEntity() || !target.hasPos() || world == null) return false;
        if (isLikelyMultiblockCore(target, world)) return true;
        TileEntity te = world.getTileEntity(target.blockX(), target.blockY(), target.blockZ());
        if (te != null) {
            Block b = world.getBlock(target.blockX(), target.blockY(), target.blockZ());
            if (GregTech5MetaItemSupport.inspectGregTechOreTile(te, b) != null) {
                return false; // GT5 / BartWorks ores use TileEntities but are not machines
            }
            return true;
        }
        Block b = world.getBlock(target.blockX(), target.blockY(), target.blockZ());
        if (b != null && (b.canProvidePower() || b.hasComparatorInputOverride())) return true;
        String id = target.registryId() != null ? target.registryId().toLowerCase() : "";
        String[] tokens = {
                "piston", "redstone", "repeater", "comparator", "dispenser", "dropper",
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
