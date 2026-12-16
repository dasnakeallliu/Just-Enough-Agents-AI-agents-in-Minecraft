package com.justenoughagents.safety;

import com.justenoughagents.config.JeaModpackConfig;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.BlockRayTraceResult;
import net.minecraft.util.math.RayTraceContext;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.math.vector.Vector3d;
import net.minecraft.world.World;

/**
 * Anti-cheat / fair-play visibility guard for Minecraft 1.16.5 Forge.
 */
public final class FairPlayGuard {
    private FairPlayGuard() {
    }

    public static boolean hasPrivilegedWorldVision(PlayerEntity player) {
        if (player == null) return false;
        if (JeaModpackConfig.isStrictFairPlayEnforced()) {
            return false;
        }
        return player.isCreative() || player.isSpectator() || player.hasPermissions(2);
    }

    public static boolean canPlayerSeeEntity(PlayerEntity player, Entity target) {
        if (player == null || target == null) return false;
        if (hasPrivilegedWorldVision(player)) return true;
        if (target.isInvisible() || target.isInvisibleTo(player)) return false;

        World level = player.level;
        Vector3d eye = player.getEyePosition(1.0F);
        Vector3d targetEye = target.getEyePosition(1.0F);
        Vector3d targetCenter = target.getBoundingBox().getCenter();
        return hasClearVisualLine(level, player, eye, targetEye)
                || hasClearVisualLine(level, player, eye, targetCenter);
    }

    public static boolean canPlayerSeeBlock(PlayerEntity player, BlockPos targetPos) {
        if (player == null || targetPos == null) return false;
        if (hasPrivilegedWorldVision(player)) return true;

        World level = player.level;
        Vector3d eye = player.getEyePosition(1.0F);
        Vector3d center = Vector3d.atCenterOf(targetPos);

        BlockRayTraceResult hit = level.clip(new RayTraceContext(eye, center, RayTraceContext.BlockMode.VISUAL, RayTraceContext.FluidMode.NONE, player));
        if (hit.getType() == RayTraceResult.Type.MISS || targetPos.equals(hit.getBlockPos())) {
            return true;
        }
        // Check a face offset slightly toward the player
        Vector3d dir = eye.subtract(center);
        if (dir.lengthSqr() > 1e-6) {
            Vector3d facePoint = center.add(dir.normalize().scale(0.49));
            BlockRayTraceResult hit2 = level.clip(new RayTraceContext(eye, facePoint, RayTraceContext.BlockMode.VISUAL, RayTraceContext.FluidMode.NONE, player));
            return hit2.getType() == RayTraceResult.Type.MISS || targetPos.equals(hit2.getBlockPos());
        }
        return false;
    }

    private static boolean hasClearVisualLine(World level, PlayerEntity player, Vector3d from, Vector3d to) {
        BlockRayTraceResult hit = level.clip(new RayTraceContext(from, to, RayTraceContext.BlockMode.VISUAL, RayTraceContext.FluidMode.NONE, player));
        return hit.getType() == RayTraceResult.Type.MISS;
    }
}
