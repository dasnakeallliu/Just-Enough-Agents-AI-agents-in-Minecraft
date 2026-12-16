package com.justenoughagents.safety;

import com.justenoughagents.config.JeaServerConfig;
import com.justenoughagents.util.Java8Compat;
import net.minecraft.command.CommandSource;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.storage.FolderName;
import net.minecraftforge.fml.loading.FMLPaths;

import java.nio.file.Files;
import java.nio.file.Path;

public final class ActionExecutor {
    private ActionExecutor() {
    }

    public static String executeOnServer(PendingActionManager.PendingAction action, MinecraftServer server, CommandSource source) {
        if (action == null || server == null || source == null) {
            return "Execution failed: missing server or command source.";
        }
        int requiredPerm = JeaServerConfig.REQUIRED_OP_LEVEL.get();
        if (!source.hasPermission(requiredPerm)) {
            return "Permission denied: requires OP permission level " + requiredPerm + ".";
        }
        try {
            if (action.type() == PendingActionManager.ActionType.EXECUTE_COMMANDS) {
                String[] lines = action.content().split("\\r?\\n");
                int ran = 0;
                int max = JeaServerConfig.MAX_COMMANDS_PER_BATCH.get();
                for (String raw : lines) {
                    String cmd = raw.trim();
                    if (cmd.isEmpty() || cmd.startsWith("#")) continue;
                    if (cmd.startsWith("/")) cmd = cmd.substring(1).trim();
                    if (++ran > max) break;
                    server.getCommands().performCommand(source, cmd);
                }
                return "Executed " + ran + " command(s) for " + action.id() + ".";
            }
            if (action.type() == PendingActionManager.ActionType.EXPORT_MCFUNCTION) {
                Path worldRoot = server.getWorldPath(FolderName.ROOT);
                Path dpRoot = worldRoot.resolve("datapacks").resolve("jea_generated");
                Path packMeta = dpRoot.resolve("pack.mcmeta");
                if (!Files.exists(packMeta)) {
                    Files.createDirectories(dpRoot);
                    Java8Compat.writeString(packMeta, "{\"pack\":{\"pack_format\":6,\"description\":\"Just Enough Agents generated functions\"}}");
                }
                Path funcRoot = dpRoot.resolve("data").resolve("jea").resolve("functions");
                Path written = PathSandbox.writeSafelyWithBackup(funcRoot, action.targetPathOrComputerId(), ".mcfunction", action.content());
                return "Wrote .mcfunction: " + written.getFileName() + " (run /reload to load).";
            }
            if (action.type() == PendingActionManager.ActionType.EXPORT_CC_LUA) {
                Path worldRoot = server.getWorldPath(FolderName.ROOT);
                String target = action.targetPathOrComputerId();
                String compId = "0";
                String fileName = target;
                int colon = target.indexOf(':');
                if (colon > 0) {
                    compId = target.substring(0, colon).replaceAll("[^0-9]", "");
                    if (compId.isEmpty()) compId = "0";
                    fileName = target.substring(colon + 1);
                }
                Path compRoot = worldRoot.resolve("computercraft").resolve("computer").resolve(compId);
                Path written = PathSandbox.writeSafelyWithBackup(compRoot, fileName, ".lua", action.content());
                return "Wrote CC Lua script to Computer #" + compId + ": " + written.getFileName();
            }
            return "Unknown action type.";
        } catch (SecurityException se) {
            return "BLOCKED BY PATH SANDBOX: " + se.getMessage();
        } catch (Exception e) {
            return "Execution failed: " + e.getMessage();
        }
    }

    public static String exportToClientSandbox(PendingActionManager.PendingAction action) {
        try {
            Path gameDir = FMLPaths.GAMEDIR.get();
            Path outRoot = gameDir.resolve("jea_exports");
            String ext = action.type() == PendingActionManager.ActionType.EXPORT_CC_LUA ? ".lua" : ".mcfunction";
            String name = action.targetPathOrComputerId().replace(':', '_');
            Path written = PathSandbox.writeSafelyWithBackup(outRoot, name, ext, action.content());
            return "Exported locally to jea_exports/" + written.getFileName();
        } catch (SecurityException se) {
            return "BLOCKED BY PATH SANDBOX: " + se.getMessage();
        } catch (Exception e) {
            return "Local export failed: " + e.getMessage();
        }
    }
}
