package com.justenoughagents.safety;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Anti-cheat / fair-play visibility guard.
 * In Survival/Adventure mode without OP permissions (cheats off or non-OP on a server),
 * restricts AI tools strictly to blocks, mobs, and players within the player's unobstructed visual line-of-sight
 * so the mod can never be used as X-Ray or ESP/Radar.
 */
public final class FairPlayGuard {
    private FairPlayGuard() {
    }

    /**
     * Returns true ONLY if the player is in Creative/Spectator mode OR has OP permission level 2+ (cheats enabled).
     */
    public static boolean hasPrivilegedWorldVision(Player player) {
        if (player == null) return false;
        if (com.justenoughagents.config.JeaModpackConfig.isStrictFairPlayEnforced()) {
            return false;
        }
        return player.isCreative() || player.isSpectator()
                || player.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER);
    }

    /**
     * Checks whether the player can legitimately see the target entity (no invisible entities, no seeing through walls).
     */
    public static boolean canPlayerSeeEntity(Player player, Entity target) {
        if (player == null || target == null) return false;
        if (hasPrivilegedWorldVision(player)) return true;
        if (target.isInvisible() || target.isInvisibleTo(player)) return false;

        Level level = player.level();
        Vec3 eye = player.getEyePosition(1.0F);
        // Check line-of-sight to both the entity's eye level and body center
        Vec3 targetEye = target.getEyePosition(1.0F);
        Vec3 targetCenter = target.getBoundingBox().getCenter();
        return hasClearVisualLine(level, player, eye, targetEye)
                || hasClearVisualLine(level, player, eye, targetCenter);
    }

    /**
     * Checks whether the player has an unobstructed visual line-of-sight to the target block (anti-X-Ray).
     */
    public static boolean canPlayerSeeBlock(Player player, BlockPos targetPos) {
        if (player == null || targetPos == null) return false;
        if (hasPrivilegedWorldVision(player)) return true;

        Level level = player.level();
        Vec3 eye = player.getEyePosition(1.0F);
        Vec3 center = Vec3.atCenterOf(targetPos);

        // First check direct ray to block center
        BlockHitResult hit = level.clip(new ClipContext(eye, center, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, player));
        if (hit.getType() == HitResult.Type.MISS || targetPos.equals(hit.getBlockPos())) {
            return true;
        }

        // Also check slightly inset points on the face closest to the player (handles edges/corners cleanly)
        Vec3 dir = eye.subtract(center).normalize().scale(0.48);
        Vec3 facePoint = center.add(dir);
        BlockHitResult faceHit = level.clip(new ClipContext(eye, facePoint, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, player));
        return faceHit.getType() == HitResult.Type.MISS || targetPos.equals(faceHit.getBlockPos());
    }

    private static boolean hasClearVisualLine(Level level, Player player, Vec3 from, Vec3 to) {
        BlockHitResult hit = level.clip(new ClipContext(from, to, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, player));
        return hit.getType() == HitResult.Type.MISS;
    }
}
