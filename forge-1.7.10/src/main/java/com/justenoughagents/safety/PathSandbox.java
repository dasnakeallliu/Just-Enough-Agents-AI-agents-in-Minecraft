package com.justenoughagents.safety;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Strict path sandbox preventing AI-proposed writes from escaping allowlisted directories (pure Java 8).
 */
public final class PathSandbox {
    private static final Pattern SAFE_NAME = Pattern.compile("^[a-zA-Z0-9_\\-./]+$");
    private static final Set<String> FORBIDDEN_SEGMENTS = new HashSet<String>(Arrays.asList(
            "..", "region", "entities", "poi", "playerdata", "advancements", "stats",
            "level.dat", "level.dat_old", "session.lock", "dim-1", "dim1", "data"
    ));
    private static final DateTimeFormatter BACKUP_FMT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneOffset.UTC);

    private PathSandbox() {
    }

    public static Path resolveSafePath(Path allowedRoot, String relativeFilePath, String requiredExt) {
        if (allowedRoot == null) throw new SecurityException("Sandbox root is null.");
        if (relativeFilePath == null || relativeFilePath.trim().isEmpty()) {
            throw new SecurityException("File path must not be blank.");
        }
        String cleaned = relativeFilePath.trim().replace('\\', '/');
        while (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.isEmpty() || cleaned.contains("..") || cleaned.contains(":") || !SAFE_NAME.matcher(cleaned).matches()) {
            throw new SecurityException("Blocked unsafe path characters or traversal: " + relativeFilePath);
        }
        if (requiredExt != null && !requiredExt.trim().isEmpty() && !cleaned.endsWith(requiredExt)) {
            cleaned = cleaned + requiredExt;
        }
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

    public static Path writeSafelyWithBackup(Path allowedRoot, String relativeFilePath, String requiredExt, String content) throws IOException {
        Path target = resolveSafePath(allowedRoot, relativeFilePath, requiredExt);
        Files.createDirectories(target.getParent());

        Path realRoot = allowedRoot.toAbsolutePath().normalize();
        Files.createDirectories(realRoot);
        Path canonicalRoot = realRoot.toRealPath();
        Path canonicalParent = target.getParent().toRealPath();
        if (!canonicalParent.startsWith(canonicalRoot)) {
            throw new SecurityException("Symlink escape detected in parent directory: " + canonicalParent);
        }
        if (Files.exists(target)) {
            Path backup = target.resolveSibling(target.getFileName().toString() + "." + BACKUP_FMT.format(Instant.now()) + ".bak");
            Files.copy(target, backup, StandardCopyOption.REPLACE_EXISTING);
        }
        Files.write(target, (content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
        return target;
    }
}
