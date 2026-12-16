package com.justenoughagents.agent;

import com.justenoughagents.util.Java8Compat;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.ProjectileHelper;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.CompoundNBT;
import net.minecraft.state.Property;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.BlockRayTraceResult;
import net.minecraft.util.math.EntityRayTraceResult;
import net.minecraft.util.math.RayTraceContext;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.math.vector.Vector3d;
import net.minecraft.world.World;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Raycasts what the player is looking at (block or entity) in Minecraft 1.16.5 Forge.
 */
public final class TargetInspector {
    public static final class TargetInfo {
        private final boolean isEntity;
        private final String registryId, displayName, modId, nbtSummary;
        private final BlockPos blockPos;
        private final Map<String, String> properties;
        private final List<String> tags;
        private final ItemStack iconStack;

        public TargetInfo(boolean isEntity, String registryId, String displayName, String modId, BlockPos blockPos,
                          Map<String, String> properties, List<String> tags, String nbtSummary, ItemStack iconStack) {
            this.isEntity = isEntity; this.registryId = registryId; this.displayName = displayName;
            this.modId = modId; this.blockPos = blockPos;
            this.properties = properties == null ? Collections.<String, String>emptyMap() : properties;
            this.tags = tags == null ? Collections.<String>emptyList() : tags;
            this.nbtSummary = nbtSummary == null ? "" : nbtSummary;
            this.iconStack = iconStack == null ? ItemStack.EMPTY : iconStack;
        }

        public boolean isEntity() { return isEntity; }
        public String registryId() { return registryId; }
        public String displayName() { return displayName; }
        public String modId() { return modId; }
        public BlockPos blockPos() { return blockPos; }
        public Map<String, String> properties() { return properties; }
        public List<String> tags() { return tags; }
        public String nbtSummary() { return nbtSummary; }
        public ItemStack iconStack() { return iconStack; }

        public String toPromptContext() {
            StringBuilder sb = new StringBuilder();
            sb.append(isEntity ? "Entity: " : "Block: ").append(displayName)
                    .append(" (").append(registryId).append(", mod: ").append(modId).append(")");
            if (blockPos != null) {
                sb.append(" at [").append(blockPos.getX()).append(", ").append(blockPos.getY()).append(", ").append(blockPos.getZ()).append("]");
            }
            if (!properties.isEmpty()) sb.append("\nProperties: ").append(properties);
            if (!Java8Compat.isBlank(nbtSummary)) sb.append("\nTileEntity/Entity NBT: ").append(nbtSummary);
            return sb.toString();
        }
    }

    private TargetInspector() {
    }

    public static TargetInfo inspectPlayerLook(PlayerEntity player, double reach) {
        return inspectPlayerLook(player, reach, true);
    }

    public static boolean isFunctionalOrMachineBlock(TargetInfo target, World level) {
        if (target == null || target.isEntity() || target.blockPos() == null || level == null) return false;
        if (MultiblockInspector.isLikelyMultiblockCore(target)) return true;
        if (level.getBlockEntity(target.blockPos()) != null) return true;
        BlockState state = level.getBlockState(target.blockPos());
        if (state.isSignalSource() || state.hasAnalogOutputSignal()) return true;
        String id = target.registryId() != null ? target.registryId().toLowerCase() : "";
        String[] tokens = {
                "piston", "redstone", "repeater", "comparator", "observer", "dispenser", "dropper",
                "hopper", "lever", "button", "lamp", "crafting_table", "anvil", "furnace", "pipe",
                "cable", "conduit", "duct", "machine", "generator", "reactor", "turbine", "controller",
                "terminal", "altar", "spawner", "portal"
        };
        for (String tok : tokens) {
            if (id.contains(tok)) return true;
        }
        return false;
    }

    public static TargetInfo inspectPlayerLook(PlayerEntity player, double reach, boolean includeNbt) {
        if (player == null) return null;
        World level = player.level;
        Vector3d eyePos = player.getEyePosition(1.0F);
        Vector3d lookVec = player.getViewVector(1.0F);
        Vector3d endPos = eyePos.add(lookVec.scale(reach));

        BlockRayTraceResult blockHit = level.clip(new RayTraceContext(eyePos, endPos, RayTraceContext.BlockMode.OUTLINE, RayTraceContext.FluidMode.NONE, player));
        double blockDistSq = blockHit.getType() != RayTraceResult.Type.MISS ? blockHit.getLocation().distanceToSqr(eyePos) : reach * reach;

        AxisAlignedBB searchBox = player.getBoundingBox().expandTowards(lookVec.scale(reach)).inflate(1.0);
        EntityRayTraceResult entityHit = ProjectileHelper.getEntityHitResult(level, player, eyePos, endPos, searchBox,
                e -> !e.isSpectator() && e.isPickable() && e != player);

        if (entityHit != null && entityHit.getLocation().distanceToSqr(eyePos) < blockDistSq) {
            Entity entity = entityHit.getEntity();
            ResourceLocation key = ForgeRegistries.ENTITIES.getKey(entity.getType());
            String regId = key != null ? key.toString() : "minecraft:unknown";
            String modId = key != null ? key.getNamespace() : "minecraft";
            String nbt = "";
            if (includeNbt) {
                try {
                    CompoundNBT tag = entity.saveWithoutId(new CompoundNBT());
                    String s = tag.toString();
                    nbt = s.length() > 400 ? s.substring(0, 400) + "..." : s;
                } catch (Exception ignored) {
                }
            }
            return new TargetInfo(true, regId, entity.getDisplayName().getString(), modId, entity.blockPosition(),
                    Collections.<String, String>emptyMap(), Collections.<String>emptyList(), nbt, ItemStack.EMPTY);
        }

        if (blockHit.getType() == RayTraceResult.Type.BLOCK) {
            BlockPos pos = blockHit.getBlockPos();
            BlockState state = level.getBlockState(pos);
            Block block = state.getBlock();
            ResourceLocation key = ForgeRegistries.BLOCKS.getKey(block);
            String regId = key != null ? key.toString() : "minecraft:air";
            String modId = key != null ? key.getNamespace() : "minecraft";
            Map<String, String> props = new LinkedHashMap<String, String>();
            for (Property<?> p : state.getProperties()) {
                props.put(p.getName(), String.valueOf(state.getValue(p)));
            }
            String nbt = "";
            if (includeNbt) {
                TileEntity te = level.getBlockEntity(pos);
                if (te != null) {
                    try {
                        String s = te.save(new CompoundNBT()).toString();
                        nbt = s.length() > 400 ? s.substring(0, 400) + "..." : s;
                    } catch (Exception ignored) {
                    }
                }
            }
            return new TargetInfo(false, regId, block.getName().getString(), modId, pos, props,
                    Collections.<String>emptyList(), nbt, new ItemStack(block));
        }
        return null;
    }

    public static TargetInfo fromItemStack(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        String regId = key != null ? key.toString() : "minecraft:air";
        String modId = key != null ? key.getNamespace() : "minecraft";
        String nbt = stack.hasTag() ? stack.getTag().toString() : "";
        if (nbt.length() > 400) nbt = nbt.substring(0, 400) + "...";
        return new TargetInfo(false, regId, stack.getHoverName().getString(), modId, null,
                Collections.<String, String>emptyMap(), Collections.<String>emptyList(), nbt, stack.copy());
    }
}
