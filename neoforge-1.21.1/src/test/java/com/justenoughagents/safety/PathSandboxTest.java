package com.justenoughagents.safety;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class PathSandboxTest {

    @TempDir
    Path tempDir;

    @Test
    void allowsValidRelativePathsAndCreatesBackupOnOverwrite() throws Exception {
        Path first = PathSandbox.writeSafelyWithBackup(tempDir, "build_tower", ".mcfunction", "say v1");
        assertTrue(Files.exists(first));
        assertEquals("say v1", Files.readString(first));

        Path second = PathSandbox.writeSafelyWithBackup(tempDir, "build_tower.mcfunction", ".mcfunction", "say v2");
        assertEquals(first, second);
        assertEquals("say v2", Files.readString(second));

        // Verify a .bak file was created in the same directory
        try (var stream = Files.list(tempDir)) {
            assertTrue(stream.anyMatch(p -> p.getFileName().toString().endsWith(".bak")));
        }
    }

    @Test
    void blocksPathTraversalAndWorldCriticalSegments() {
        assertThrows(SecurityException.class, () ->
                PathSandbox.resolveSafePath(tempDir, "../../level.dat", ".mcfunction"));
        assertThrows(SecurityException.class, () ->
                PathSandbox.resolveSafePath(tempDir, "region/r.0.0.mca", ".lua"));
        assertThrows(SecurityException.class, () ->
                PathSandbox.resolveSafePath(tempDir, "C:/Windows/system32/evil.lua", ".lua"));
    }
}
