package com.justenoughagents.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.core.registries.BuiltInRegistries;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Raycasts what the player is looking at (block or entity) and builds structured context
 * for both the floating Sight HUD and the AI Agent.
 */
public final class TargetInspector {
    public record TargetInfo(
            boolean isEntity,
            String registryId,
            String displayName,
            String modId,
            BlockPos blockPos,
            Map<String, String> properties,
            List<String> tags,
            String nbtSummary,
            ItemStack iconStack
    ) {
        /**
         * Short, player-friendly 1-line summary for chat bubbles and Sight HUD queries.
         * Deep blockstate properties, tags, NBT, and Jade telemetry remain in {@link #toPromptContext()}
         * (exposed via the {@code inspect_target} tool).
         */
        public String toShortSummary() {
            StringBuilder sb = new StringBuilder();
            boolean isHoveredItem = properties != null && "hovered_item_gui".equals(properties.get("source"));
            if (isHoveredItem) {
                sb.append("Item: ").append(displayName).append(" (").append(registryId);
                String cnt = properties.get("stackCount");
                if (cnt != null && !cnt.isBlank()) {
                    sb.append(" x").append(cnt);
                }
                sb.append(")");
            } else if (isEntity) {
                sb.append("Entity: ").append(displayName);
                String hp = properties != null ? properties.get("health") : null;
                if (hp != null && !hp.isBlank()) {
                    sb.append(" (HP ").append(hp).append(")");
                }
            } else {
                sb.append("Block: ").append(displayName).append(" (").append(registryId).append(")");
                if (blockPos != null) {
                    sb.append(" at [").append(blockPos.getX()).append(", ")
                            .append(blockPos.getY()).append(", ").append(blockPos.getZ()).append("]");
                }
            }
            return sb.toString();
        }

        public String toPromptContext() {
            StringBuilder sb = new StringBuilder();
            sb.append(isEntity ? "Entity: " : "Block: ").append(displayName)
                    .append(" (").append(registryId).append(", mod: ").append(modId).append(")");
            if (blockPos != null) {
                sb.append(" at [").append(blockPos.getX()).append(", ")
                        .append(blockPos.getY()).append(", ").append(blockPos.getZ()).append("]");
            }
            if (!properties.isEmpty()) {
                sb.append("\nProperties: ").append(properties);
            }
            if (!tags.isEmpty()) {
                sb.append("\nTags: ").append(String.join(", ", tags.subList(0, Math.min(tags.size(), 10))));
            }
            if (nbtSummary != null && !nbtSummary.isBlank()) {
                sb.append("\nBlockEntity/Entity NBT: ").append(nbtSummary);
            }
            if (blockPos != null || isEntity) {
                try {
                    String jadeInfo = com.justenoughagents.client.compat.JadeCompat.getRecentJadeContext();
                    if (jadeInfo != null && !jadeInfo.isBlank()) {
                        sb.append("\n[Jade / Jade Addons Live Info]\n").append(jadeInfo);
                    }
                } catch (Throwable ignored) {
                }
            }
            return sb.toString();
        }
    }

    private TargetInspector() {
    }

    public static TargetInfo inspectPlayerLook(Player player, double reach) {
        return inspectPlayerLook(player, reach, true);
    }

    /**
     * Returns true when the looked-at target is a machine, BlockEntity, redstone/mechanical block,
     * interactive workstation, or multiblock core — false for plain terrain blocks (dirt, stone, grass, logs) or entities.
     */
    public static boolean isFunctionalOrMachineBlock(TargetInfo target, Level level) {
        if (target == null || target.isEntity() || target.blockPos() == null || level == null) {
            return false;
        }
        if (MultiblockInspector.isLikelyMultiblockCore(target)) {
            return true;
        }
        if (level.getBlockEntity(target.blockPos()) != null) {
            return true;
        }
        BlockState state = level.getBlockState(target.blockPos());
        if (state.isSignalSource() || state.hasAnalogOutputSignal()) {
            return true;
        }
        String id = target.registryId() != null ? target.registryId().toLowerCase() : "";
        String[] functionalTokens = {
                "piston", "redstone", "repeater", "comparator", "observer", "dispenser", "dropper",
                "hopper", "lever", "button", "pressure_plate", "tripwire", "lamp", "note_block",
                "crafting_table", "anvil", "grindstone", "loom", "smithing_table", "stonecutter",
                "composter", "respawn_anchor", "portal", "cauldron", "furnace", "smoker", "brewing",
                "pipe", "cable", "conduit", "duct", "tube", "pump", "gear", "shaft", "cog", "belt",
                "valve", "hatch", "bus", "machine", "generator", "reactor", "turbine", "crusher",
                "press", "mixer", "deployer", "funnel", "chute", "motor", "relay", "capacitor",
                "battery", "charger", "terminal", "controller", "altar", "pylon", "spawner", "casing"
        };
        for (String tok : functionalTokens) {
            if (id.contains(tok)) {
                return true;
            }
        }
        return false;
    }

    public static TargetInfo inspectPlayerLook(Player player, double reach, boolean includeNbt) {
        if (player == null) return null;
        Level level = player.level();
        Vec3 eyePos = player.getEyePosition(1.0F);
        Vec3 lookVec = player.getViewVector(1.0F);
        Vec3 endPos = eyePos.add(lookVec.scale(reach));

        BlockHitResult blockHit = level.clip(new ClipContext(
                eyePos, endPos, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player
        ));
        double blockDistSq = blockHit.getType() == HitResult.Type.MISS
                ? reach * reach
                : blockHit.getLocation().distanceToSqr(eyePos);

        AABB searchBox = player.getBoundingBox().expandTowards(lookVec.scale(reach)).inflate(1.0);
        EntityHitResult entityHit = ProjectileUtil.getEntityHitResult(
                level, player, eyePos, endPos, searchBox,
                e -> !e.isSpectator() && e.isPickable(),
                0.2F
        );

        if (entityHit != null && entityHit.getLocation().distanceToSqr(eyePos) < blockDistSq) {
            return fromEntity(entityHit.getEntity());
        }
        if (blockHit.getType() == HitResult.Type.BLOCK) {
            return fromBlock(level, blockHit.getBlockPos(), includeNbt);
        }
        return null;
    }

    public static TargetInfo fromBlock(Level level, BlockPos pos) {
        return fromBlock(level, pos, true);
    }

    public static TargetInfo fromBlock(Level level, BlockPos pos, boolean includeNbt) {
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) return null;

        Identifier key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        String regId = key != null ? key.toString() : "minecraft:air";
        String modId = key != null ? key.getNamespace() : "minecraft";
        ItemStack icon = new ItemStack(state.getBlock());
        String displayName = state.getBlock().getName().getString();

        Map<String, String> props = new LinkedHashMap<>();
        for (Property<?> prop : state.getProperties()) {
            props.put(prop.getName(), state.getValue(prop).toString());
        }

        List<String> tags = new ArrayList<>();
        if (includeNbt) {
            state.typeHolder().tags().forEach(t -> tags.add("#" + t.location()));
        }

        String nbt = "";
        if (includeNbt) {
            BlockEntity be = level.getBlockEntity(pos);
            if (be != null) {
                try {
                    CompoundTag tag = be.saveWithoutMetadata(level.registryAccess());
                    String raw = tag.toString();
                    nbt = raw.length() > 500 ? raw.substring(0, 500) + "...(truncated)" : raw;
                } catch (Exception ignored) {
                }
            }
        }

        return new TargetInfo(false, regId, displayName, modId, pos, props, tags, nbt, icon);
    }

    public static TargetInfo fromEntity(Entity entity) {
        Identifier key = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
        String regId = key != null ? key.toString() : "minecraft:unknown";
        String modId = key != null ? key.getNamespace() : "minecraft";
        String displayName = entity.getDisplayName().getString();

        Map<String, String> props = new LinkedHashMap<>();
        props.put("uuid", entity.getStringUUID());
        if (entity instanceof net.minecraft.world.entity.LivingEntity living) {
            props.put("health", String.format("%.1f / %.1f", living.getHealth(), living.getMaxHealth()));
        }

        return new TargetInfo(true, regId, displayName, modId, entity.blockPosition(), props, List.of(), "", ItemStack.EMPTY);
    }

    public static TargetInfo fromItemStack(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        Identifier key = BuiltInRegistries.ITEM.getKey(stack.getItem());
        String regId = key != null ? key.toString() : "minecraft:air";
        String modId = key != null ? key.getNamespace() : "minecraft";
        String displayName = stack.getHoverName().getString();

        Map<String, String> props = new LinkedHashMap<>();
        props.put("source", "hovered_item_gui");
        props.put("stackCount", String.valueOf(stack.getCount()));
        props.put("maxStackSize", String.valueOf(stack.getMaxStackSize()));

        List<String> tags = new ArrayList<>();
        stack.typeHolder().tags().forEach(t -> tags.add("#" + t.location()));

        String nbt = "";
        if (!stack.getComponents().isEmpty()) {
            String raw = stack.getComponents().toString();
            nbt = raw.length() > 500 ? raw.substring(0, 500) + "...(truncated)" : raw;
        }

        return new TargetInfo(false, regId, displayName, modId, null, props, tags, nbt, stack.copy());
    }
}
