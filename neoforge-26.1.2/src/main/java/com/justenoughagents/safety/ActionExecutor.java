package com.justenoughagents.safety;

import com.justenoughagents.config.JeaServerConfig;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.loading.FMLPaths;

import java.nio.file.Path;

/**
 * Executes an explicitly approved PendingAction safely within PathSandbox and OP permission bounds.
 */
public final class ActionExecutor {
    private ActionExecutor() {
    }

    /**
     * Executes a PendingAction on the server (singleplayer integrated server or dedicated server).
     */
    public static String executeOnServer(PendingActionManager.PendingAction action, MinecraftServer server, CommandSourceStack source) {
        if (action == null) {
            return "Action not found or expired.";
        }
        int requiredOp = JeaServerConfig.REQUIRED_OP_LEVEL.get();
        net.minecraft.server.permissions.Permission requiredPerm = requiredOp >= 4
                ? net.minecraft.server.permissions.Permissions.COMMANDS_OWNER
                : (requiredOp >= 3
                ? net.minecraft.server.permissions.Permissions.COMMANDS_ADMIN
                : net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER);
        if (source != null && !source.permissions().hasPermission(requiredPerm)) {
            return "Permission denied: requires OP level " + requiredOp + " to approve this action.";
        }

        try {
            return switch (action.type()) {
                case EXPORT_MCFUNCTION -> {
                    if (!JeaServerConfig.ALLOW_SCRIPT_EXPORT.get()) {
                        yield "Server config has disabled script exports.";
                    }
                    Path worldRoot = server.getWorldPath(LevelResource.ROOT);
                    Path datapackRoot = worldRoot.resolve("datapacks").resolve("jea_generated");
                    PathSandbox.ensureDatapackMeta(datapackRoot);
                    Path functionsRoot = datapackRoot.resolve("data").resolve("jea").resolve("functions");
                    Path written = PathSandbox.writeSafelyWithBackup(
                            functionsRoot,
                            action.targetPathOrComputerId(),
                            ".mcfunction",
                            action.content()
                    );
                    yield "Exported .mcfunction safely to: " + written + " (run /reload then /function jea:"
                            + stripExt(action.targetPathOrComputerId(), ".mcfunction") + ")";
                }
                case EXPORT_CC_LUA -> {
                    if (!JeaServerConfig.ALLOW_SCRIPT_EXPORT.get()) {
                        yield "Server config has disabled script exports.";
                    }
                    Path worldRoot = server.getWorldPath(LevelResource.ROOT);
                    String[] parts = action.targetPathOrComputerId().split(":", 2);
                    String computerId = parts.length == 2 ? parts[0].replaceAll("[^0-9]", "") : "0";
                    if (computerId.isEmpty()) computerId = "0";
                    String fileName = parts.length == 2 ? parts[1] : action.targetPathOrComputerId();
                    Path ccRoot = worldRoot.resolve("computercraft").resolve("computer").resolve(computerId);
                    Path written = PathSandbox.writeSafelyWithBackup(ccRoot, fileName, ".lua", action.content());
                    yield "Exported CC Lua script safely to computer #" + computerId + ": " + written;
                }
                case EXECUTE_COMMANDS -> {
                    if (!JeaServerConfig.ALLOW_COMMAND_EXECUTION.get()) {
                        yield "Server config has disabled command execution.";
                    }
                    int maxBatch = JeaServerConfig.MAX_COMMANDS_PER_BATCH.get();
                    String[] lines = action.content().split("\\r?\\n");
                    int executed = 0;
                    CommandSourceStack execSource = source != null ? source : server.createCommandSourceStack();
                    for (String raw : lines) {
                        String cmd = raw.trim();
                        if (cmd.isEmpty() || cmd.startsWith("#")) continue;
                        if (cmd.startsWith("/")) cmd = cmd.substring(1);
                        if (executed >= maxBatch) {
                            yield "Stopped after safety cap of " + maxBatch + " commands.";
                        }
                        server.getCommands().performPrefixedCommand(execSource, cmd);
                        executed++;
                    }
                    yield "Executed " + executed + " command(s) safely.";
                }
            };
        } catch (SecurityException se) {
            return "BLOCKED BY PATH SANDBOX: " + se.getMessage();
        } catch (Exception e) {
            return "Execution failed: " + e.getMessage();
        }
    }

    /**
     * Client-side fallback export when connected to a server without JEA: writes safely into .minecraft/jea_scripts/.
     */
    public static String exportToClientSandbox(PendingActionManager.PendingAction action) {
        if (action == null) {
            return "Action not found or expired.";
        }
        try {
            Path clientScriptsRoot = FMLPaths.GAMEDIR.get().resolve("jea_scripts");
            String ext = switch (action.type()) {
                case EXPORT_MCFUNCTION, EXECUTE_COMMANDS -> ".mcfunction";
                case EXPORT_CC_LUA -> ".lua";
            };
            String fileName = action.targetPathOrComputerId();
            if (fileName.contains(":")) {
                fileName = fileName.substring(fileName.indexOf(':') + 1);
            }
            if (fileName.isBlank()) {
                fileName = action.id().toLowerCase();
            }
            Path written = PathSandbox.writeSafelyWithBackup(clientScriptsRoot, fileName, ext, action.content());
            return "Saved locally to sandbox: " + written;
        } catch (SecurityException se) {
            return "BLOCKED BY PATH SANDBOX: " + se.getMessage();
        } catch (Exception e) {
            return "Local export failed: " + e.getMessage();
        }
    }

    private static String stripExt(String name, String ext) {
        String cleaned = name.replace('\\', '/');
        while (cleaned.startsWith("/")) cleaned = cleaned.substring(1);
        return cleaned.endsWith(ext) ? cleaned.substring(0, cleaned.length() - ext.length()) : cleaned;
    }
}
