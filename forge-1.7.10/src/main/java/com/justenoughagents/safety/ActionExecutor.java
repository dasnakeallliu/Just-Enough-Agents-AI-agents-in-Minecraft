package com.justenoughagents.safety;

import com.justenoughagents.config.JeaApiKeyStore;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.common.DimensionManager;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;

/**
 * Executes approved commands and writes sandboxed .mcfunction / ComputerCraft Lua files in 1.7.10 Forge (Java 8).
 */
public final class ActionExecutor {
    private ActionExecutor() {
    }

    public static String executeOnServer(PendingActionManager.PendingAction action, MinecraftServer server, EntityPlayerMP player) {
        if (action == null) return "Action is null.";
        if (action.type() == PendingActionManager.ActionType.EXECUTE_COMMANDS) {
            if (player == null || server == null) return "Server/player unavailable.";
            boolean isOp = player.canCommandSenderUseCommand(2, "gamemode")
                    || (server.isSinglePlayer() && server.getServerOwner() != null && server.getServerOwner().equals(player.getCommandSenderName()));
            if (!isOp) {
                return "Permission denied: OP (level 2+) is required to run commands.";
            }
            String[] lines = action.content().split("\\r?\\n");
            int ran = 0;
            for (String raw : lines) {
                String cmd = raw.trim();
                if (cmd.isEmpty() || cmd.startsWith("#")) continue;
                if (cmd.startsWith("/")) cmd = cmd.substring(1);
                server.getCommandManager().executeCommand(player, cmd);
                ran++;
            }
            return "Executed " + ran + " command(s) on server.";
        }
        try {
            File worldDir = DimensionManager.getCurrentSaveRootDirectory();
            Path worldRoot = worldDir != null ? worldDir.toPath() : JeaApiKeyStore.resolveGameDir();
            if (action.type() == PendingActionManager.ActionType.EXPORT_MCFUNCTION) {
                Path fnRoot = worldRoot.resolve("jea_functions");
                Path written = PathSandbox.writeSafelyWithBackup(fnRoot, action.targetPathOrComputerId(), ".mcfunction", action.content());
                return "Saved command script to " + written.getFileName() + ".";
            }
            if (action.type() == PendingActionManager.ActionType.EXPORT_CC_LUA) {
                String[] parts = action.targetPathOrComputerId().split(":", 2);
                String computerId = parts.length > 0 && parts[0].matches("\\d+") ? parts[0] : "0";
                String fileName = parts.length > 1 ? parts[1] : "jea_script.lua";
                Path ccRoot = worldRoot.resolve("computer").resolve(computerId);
                Path written = PathSandbox.writeSafelyWithBackup(ccRoot, fileName, ".lua", action.content());
                return "Saved ComputerCraft Lua to computer/" + computerId + "/" + written.getFileName() + ".";
            }
        } catch (IOException e) {
            return "Failed to write file: " + e.getMessage();
        } catch (SecurityException se) {
            return "Sandbox blocked write: " + se.getMessage();
        }
        return "Unknown action type.";
    }

    public static String exportToClientSandbox(PendingActionManager.PendingAction action) {
        try {
            Path root = JeaApiKeyStore.resolveGameDir().resolve("jea_scripts");
            String ext = action.type() == PendingActionManager.ActionType.EXPORT_CC_LUA ? ".lua" : ".mcfunction";
            String name = action.targetPathOrComputerId().replace(':', '_');
            Path written = PathSandbox.writeSafelyWithBackup(root, name, ext, action.content());
            return "Exported locally to jea_scripts/" + written.getFileName();
        } catch (Exception e) {
            return "Client export failed: " + e.getMessage();
        }
    }
}
