package com.justenoughagents.safety;

import com.justenoughagents.config.JeaConfig;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

/**
 * Anti-X-Ray / anti-ESP line-of-sight guard for Minecraft 1.12.2 Forge.
 */
public final class FairPlayGuard {
    private FairPlayGuard() {
    }

    public static boolean hasPrivilegedWorldVision(EntityPlayer player) {
        if (player == null) return false;
        if (JeaConfig.enforceStrictFairPlay) return false;
        return player.isCreative() || player.isSpectator() || player.canUseCommand(2, "");
    }

    public static boolean canPlayerSeeEntity(EntityPlayer player, Entity target) {
        if (player == null || target == null) return false;
        if (hasPrivilegedWorldVision(player)) return true;
        if (target.isInvisible() || target.isInvisibleToPlayer(player)) return false;

        World world = player.world;
        Vec3d eye = new Vec3d(player.posX, player.posY + player.getEyeHeight(), player.posZ);
        Vec3d targetEye = new Vec3d(target.posX, target.posY + target.getEyeHeight(), target.posZ);
        Vec3d targetCenter = new Vec3d(target.posX, target.posY + target.height * 0.5, target.posZ);
        return hasClearLine(world, eye, targetEye) || hasClearLine(world, eye, targetCenter);
    }

    public static boolean canPlayerSeeBlock(EntityPlayer player, BlockPos pos) {
        if (player == null || pos == null) return false;
        if (hasPrivilegedWorldVision(player)) return true;

        World world = player.world;
        Vec3d eye = new Vec3d(player.posX, player.posY + player.getEyeHeight(), player.posZ);
        Vec3d center = new Vec3d(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
        RayTraceResult hit = world.rayTraceBlocks(eye, center, false, true, false);
        return hit == null || hit.typeOfHit == RayTraceResult.Type.MISS || pos.equals(hit.getBlockPos());
    }

    private static boolean hasClearLine(World world, Vec3d from, Vec3d to) {
        RayTraceResult hit = world.rayTraceBlocks(from, to, false, true, false);
        return hit == null || hit.typeOfHit == RayTraceResult.Type.MISS;
    }
}
