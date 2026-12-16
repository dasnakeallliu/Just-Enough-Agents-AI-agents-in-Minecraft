package com.justenoughagents.safety;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Strict path sandbox preventing AI-proposed file writes from escaping allowlisted directories
 * or touching critical Minecraft world save files (level.dat, region/, playerdata/, etc.).
 */
public final class PathSandbox {
    private static final Pattern SAFE_NAME = Pattern.compile("^[a-zA-Z0-9_\\-./]+$");
    private static final Set<String> FORBIDDEN_SEGMENTS = Set.of(
            "..", "region", "entities", "poi", "playerdata", "advancements", "stats",
            "level.dat", "level.dat_old", "session.lock", "dim-1", "dim1", "data"
    );
    private static final DateTimeFormatter BACKUP_FMT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneOffset.UTC);

    private PathSandbox() {
    }

    /**
     * Resolves a relative file path inside an allowlisted sandbox root and validates it cannot escape.
     *
     * @param allowedRoot      Canonical root directory (e.g., world/datapacks/jea_generated/data/jea/functions).
     * @param relativeFilePath Relative file path proposed by the AI or user.
     * @param requiredExt      Required file extension (e.g., ".mcfunction" or ".lua").
     * @return Safe normalized target Path inside allowedRoot.
     */
    public static Path resolveSafePath(Path allowedRoot, String relativeFilePath, String requiredExt) {
        if (allowedRoot == null) {
            throw new SecurityException("Sandbox root is null.");
        }
        if (relativeFilePath == null || relativeFilePath.isBlank()) {
            throw new SecurityException("File path must not be blank.");
        }
        String cleaned = relativeFilePath.trim().replace('\\', '/');
        while (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.isEmpty() || cleaned.contains("..") || cleaned.contains(":") || !SAFE_NAME.matcher(cleaned).matches()) {
            throw new SecurityException("Blocked unsafe path characters or traversal: " + relativeFilePath);
        }
        if (requiredExt != null && !requiredExt.isBlank() && !cleaned.endsWith(requiredExt)) {
            cleaned = cleaned + requiredExt;
        }

        // Check every path segment against forbidden world-save names
        for (String seg : cleaned.split("/")) {
            String lower = seg.toLowerCase();
            if (lower.isEmpty() || FORBIDDEN_SEGMENTS.contains(lower)) {
                throw new SecurityException("Blocked protected path segment '" + seg + "' in: " + relativeFilePath);
            }
        }

        Path normalizedRoot = allowedRoot.toAbsolutePath().normalize();
        Path target = normalizedRoot.resolve(cleaned).normalize();
        if (!target.startsWith(normalizedRoot) || target.equals(normalizedRoot)) {
            throw new SecurityException("Path escapes sandbox root: " + target);
        }
        if (Files.isSymbolicLink(target)) {
            throw new SecurityException("Refusing to write through symbolic link: " + target);
        }
        return target;
    }

    /**
     * Writes UTF-8 content safely inside the sandbox, creating a timestamped .bak backup if overwriting.
     */
    public static Path writeSafelyWithBackup(Path allowedRoot, String relativeFilePath, String requiredExt, String content) throws IOException {
        Path target = resolveSafePath(allowedRoot, relativeFilePath, requiredExt);
        Files.createDirectories(target.getParent());

        // Double-check parent canonical path against root canonical path to defeat symlinked parent dirs
        Path realRoot = allowedRoot.toAbsolutePath().normalize();
        Files.createDirectories(realRoot);
        Path canonicalRoot = realRoot.toRealPath();
        Path canonicalParent = target.getParent().toRealPath();
        if (!canonicalParent.startsWith(canonicalRoot)) {
            throw new SecurityException("Symlink escape detected in parent directory: " + canonicalParent);
        }

        if (Files.exists(target)) {
            String ts = BACKUP_FMT.format(Instant.now());
            Path backup = target.resolveSibling(target.getFileName().toString() + "." + ts + ".bak");
            Files.copy(target, backup, StandardCopyOption.REPLACE_EXISTING);
        }
        Files.writeString(target, content == null ? "" : content, StandardCharsets.UTF_8);
        return target;
    }

    /**
     * Ensures the jea_generated datapack folder has a valid pack.mcmeta for Minecraft 1.20.1 (pack_format 15).
     */
    public static void ensureDatapackMeta(Path datapackRoot) throws IOException {
        Files.createDirectories(datapackRoot);
        Path meta = datapackRoot.resolve("pack.mcmeta");
        if (!Files.exists(meta)) {
            String json = """
                    {
                      "pack": {
                        "pack_format": 15,
                        "description": "Just Enough Agents generated functions"
                      }
                    }
                    """;
            Files.writeString(meta, json, StandardCharsets.UTF_8);
        }
    }
}
