package com.justenoughagents.safety;

import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;

/**
 * Survival / Non-OP Fair-Play Line-of-Sight Guard for Minecraft 1.7.10 Forge (pure Java 8).
 * Uses 1.7.10 Vec3.createVectorHelper + World.rayTraceBlocks -> MovingObjectPosition.
 */
public final class FairPlayGuard {
    private FairPlayGuard() {
    }

    public static boolean hasPrivilegedWorldVision(EntityPlayer player) {
        if (player == null) return false;
        if (player.capabilities != null && player.capabilities.isCreativeMode) {
            return true;
        }
        try {
            if (player.canCommandSenderUseCommand(2, "gamemode")) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static boolean canPlayerSeeBlock(EntityPlayer player, int bx, int by, int bz) {
        if (player == null || player.worldObj == null) return false;
        if (hasPrivilegedWorldVision(player)) return true;
        World world = player.worldObj;
        Vec3 eye = Vec3.createVectorHelper(player.posX, player.posY + player.getEyeHeight(), player.posZ);
        Vec3 target = Vec3.createVectorHelper(bx + 0.5D, by + 0.5D, bz + 0.5D);
        MovingObjectPosition hit = world.rayTraceBlocks(eye, target, false);
        if (hit == null) return true;
        if (hit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK) {
            return hit.blockX == bx && hit.blockY == by && hit.blockZ == bz;
        }
        return true;
    }

    public static boolean canPlayerSeeEntity(EntityPlayer player, Entity entity) {
        if (player == null || entity == null || player.worldObj == null) return false;
        if (hasPrivilegedWorldVision(player)) return true;
        if (entity.isInvisible()) return false;
        Vec3 eye = Vec3.createVectorHelper(player.posX, player.posY + player.getEyeHeight(), player.posZ);
        Vec3 target = Vec3.createVectorHelper(entity.posX, entity.posY + entity.getEyeHeight() * 0.5D, entity.posZ);
        MovingObjectPosition hit = player.worldObj.rayTraceBlocks(eye, target, false);
        return hit == null || hit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK;
    }
}
