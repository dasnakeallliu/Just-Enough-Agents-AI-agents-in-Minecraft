package com.justenoughagents.safety;

import com.justenoughagents.config.JeaConfig;
import net.minecraft.command.ICommandSender;
import net.minecraft.server.MinecraftServer;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Executes approved or auto-approved actions on Minecraft 1.12.2 Forge with strict OP & PathSandbox enforcement.
 */
public final class ActionExecutor {
    private ActionExecutor() {
    }

    public static String executeOnServer(PendingActionManager.PendingAction action, MinecraftServer server, ICommandSender sender) {
        if (action == null || server == null || sender == null) {
            return "Execution aborted: server or sender unavailable.";
        }
        try {
            if (action.type() == PendingActionManager.ActionType.EXPORT_CC_LUA) {
                if (!JeaConfig.allowComputerCraftLua) {
                    return "Blocked: ComputerCraft Lua exports are disabled by modpack config.";
                }
                if (!sender.canUseCommand(2, "")) {
                    return "Denied: OP level 2+ required to write ComputerCraft Lua scripts on server.";
                }
                String[] parts = action.targetPathOrComputerId().split(":", 2);
                String compId = parts.length > 0 && parts[0].matches("\\d+") ? parts[0] : "0";
                String fileName = parts.length > 1 ? parts[1] : "jea_script.lua";
                File worldDir = server.getActiveAnvilConverter().getFile(server.getFolderName(), "");
                Path compRoot = worldDir.toPath().resolve("computer").resolve(compId);
                Path written = PathSandbox.writeSafelyWithBackup(compRoot, fileName, ".lua", action.content());
                return "Wrote ComputerCraft Lua script: " + written.getFileName() + " (Computer #" + compId + ")";
            }

            if (!JeaConfig.allowCommandProposals) {
                return "Blocked: Command proposals are disabled by modpack config.";
            }
            if (!sender.canUseCommand(2, "")) {
                return "Denied: OP level 2+ (cheats enabled) required to execute commands.";
            }

            if (action.type() == PendingActionManager.ActionType.EXPORT_MCFUNCTION) {
                File worldDir = server.getActiveAnvilConverter().getFile(server.getFolderName(), "");
                Path fnRoot = worldDir.toPath().resolve("data").resolve("functions").resolve("jea");
                Path written = PathSandbox.writeSafelyWithBackup(fnRoot, action.targetPathOrComputerId(), ".mcfunction", action.content());
                return "Wrote 1.12.2 function: data/functions/jea/" + written.getFileName() + " (run /reload then /function jea:...)";
            }

            // EXECUTE_COMMANDS
            String[] lines = action.content().split("\\r?\\n");
            int executed = 0;
            for (String raw : lines) {
                String cmd = raw.trim();
                if (cmd.isEmpty() || cmd.startsWith("#")) continue;
                if (cmd.startsWith("/")) cmd = cmd.substring(1);
                server.getCommandManager().executeCommand(sender, cmd);
                executed++;
                if (executed >= 25) break;
            }
            return "Executed " + executed + " command(s) on server.";
        } catch (SecurityException se) {
            return "BLOCKED BY PATH SANDBOX: " + se.getMessage();
        } catch (Exception e) {
            return "Execution failed: " + e.getMessage();
        }
    }

    public static String exportToClientSandbox(PendingActionManager.PendingAction action) {
        try {
            Path root = Paths.get("jea_local", "exports");
            String ext = action.type() == PendingActionManager.ActionType.EXPORT_CC_LUA ? ".lua" : ".mcfunction";
            String name = action.targetPathOrComputerId().replace(':', '_');
            Path written = PathSandbox.writeSafelyWithBackup(root, name, ext, action.content());
            return "Exported locally to " + written;
        } catch (Exception e) {
            return "Local export failed: " + e.getMessage();
        }
    }
}
