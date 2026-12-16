package com.justenoughagents.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SkillManagerTest {

    @TempDir
    Path gameDir;

    @Test
    void savesListsTogglesDeletesAndBuildsPromptForSkills() throws Exception {
        Path saved = SkillManager.saveSkill(gameDir, "Create Automation", "---\nname: Create Automation\n---\nAlways check stress units.");
        assertTrue(Files.isRegularFile(saved));
        assertTrue(saved.toString().endsWith("SKILL.md"));

        List<SkillManager.SkillEntry> skills = SkillManager.listSkills(gameDir);
        assertTrue(skills.stream().anyMatch(s -> s.id().equals("create-automation") && s.enabled()));

        String promptOn = SkillManager.buildActiveSkillsPromptSection(gameDir, 4000);
        assertTrue(promptOn.contains("Always check stress units."));

        SkillManager.setSkillEnabled(gameDir, "create-automation", false);
        String promptOff = SkillManager.buildActiveSkillsPromptSection(gameDir, 4000);
        assertFalse(promptOff.contains("Always check stress units."));

        assertTrue(SkillManager.deleteSkill(gameDir, "create-automation"));
        assertTrue(SkillManager.listSkills(gameDir).stream().noneMatch(s -> s.id().equals("create-automation")));
    }

    @Test
    void sanitizesUnsafeSkillNames() {
        assertEquals("evil-path", SkillManager.sanitizeSkillId("../../evil path!!"));
        assertThrows(IllegalArgumentException.class, () -> SkillManager.sanitizeSkillId("   "));
    }
}
