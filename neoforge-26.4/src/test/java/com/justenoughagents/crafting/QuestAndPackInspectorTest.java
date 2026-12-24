package com.justenoughagents.crafting;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class QuestAndPackInspectorTest {

    @TempDir
    Path gameDir;

    @Test
    void readsJeapackMdGuideAndBuildsPromptSection() throws Exception {
        Files.writeString(gameDir.resolve("jeapack.md"), "# My Skyblock Pack\nNever recommend mining; use Ex Nihilo sieving.");
        assertTrue(QuestAndPackInspector.findJeapackFile(gameDir).isPresent());
        String section = QuestAndPackInspector.buildJeapackPromptSection(gameDir, 2000);
        assertTrue(section.contains("Ex Nihilo sieving"));
    }

    @Test
    void parsesFtbQuestsSnbtAndBetterQuestingJson() throws Exception {
        Path ftb = gameDir.resolve("config/ftbquests/quests/chapters/getting_started.snbt");
        Files.createDirectories(ftb.getParent());
        Files.writeString(ftb, """
                {
                  id: "0001"
                  title: "Getting Started"
                  quests: [
                    {
                      id: "Q1"
                      title: "First Steel"
                      subtitle: "Metallurgic Infuser"
                      description: ["Combine iron and coal in the infuser."]
                      tasks: [{ item: "mekanism:ingot_steel", type: "item" }]
                    }
                  ]
                }
                """);

        Path bq = gameDir.resolve("config/betterquesting/DefaultQuests.json");
        Files.createDirectories(bq.getParent());
        Files.writeString(bq, """
                {
                  "questDatabase:9": {
                    "0:10": {
                      "properties:10": {
                        "betterquesting:10": {
                          "name:8": "Brass Age",
                          "desc:8": "Mix copper and zinc in a Create basin."
                        }
                      },
                      "tasks:9": {
                        "0:10": { "id:8": "create:brass_ingot" }
                      }
                    }
                  }
                }
                """);

        String overview = QuestAndPackInspector.inspectQuests(gameDir, "", 10);
        assertTrue(overview.contains("Getting Started"));
        assertTrue(overview.contains("Better Questing"));

        String ftbHit = QuestAndPackInspector.inspectQuests(gameDir, "ingot_steel", 10);
        assertTrue(ftbHit.contains("First Steel"));
        assertTrue(ftbHit.contains("Metallurgic Infuser"));

        String bqHit = QuestAndPackInspector.inspectQuests(gameDir, "brass", 10);
        assertTrue(bqHit.contains("Brass Age"));
        assertTrue(bqHit.contains("create:brass_ingot"));
    }

    @Test
    void inspectsCompletedAndInProgressQuestsForFtbAndBetterQuesting() throws Exception {
        // Definitions
        Path ftbDef = gameDir.resolve("config/ftbquests/quests/chapters/getting_started.snbt");
        Files.createDirectories(ftbDef.getParent());
        Files.writeString(ftbDef, """
                {
                  id: "0001"
                  title: "Getting Started"
                  quests: [
                    {
                      id: "Q_STEEL"
                      title: "First Steel"
                      tasks: [{ id: "T_STEEL", item: "mekanism:ingot_steel", type: "item" }]
                    },
                    {
                      id: "Q_COAL"
                      title: "Coal Generator"
                      tasks: [{ id: "T_COAL", item: "minecraft:coal", type: "item" }]
                    }
                  ]
                }
                """);
        Path bqDef = gameDir.resolve("config/betterquesting/DefaultQuests.json");
        Files.createDirectories(bqDef.getParent());
        Files.writeString(bqDef, """
                {
                  "questDatabase:9": {
                    "0:10": {
                      "questID:3": 7,
                      "properties:10": { "betterquesting:10": { "name:8": "Brass Age", "desc:8": "Make brass." } },
                      "tasks:9": { "0:10": { "id:8": "create:brass_ingot" } }
                    }
                  }
                }
                """);

        // World save progress (FTB Teams party + FTB Quests + Better Questing + usercache)
        Path worldDir = gameDir.resolve("saves/TestWorld");
        String playerUuid = "11111111-2222-3333-4444-555555555555";
        String partyUuid = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";

        Files.writeString(gameDir.resolve("usercache.json"),
                "[{\"name\":\"Steve\",\"uuid\":\"" + playerUuid + "\"}]");

        Path teamFile = worldDir.resolve("ftbteams/party/" + partyUuid + ".snbt");
        Files.createDirectories(teamFile.getParent());
        Files.writeString(teamFile, """
                {
                  id: "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
                  ranks: {
                    "11111111-2222-3333-4444-555555555555": "owner"
                  }
                }
                """);

        Path ftbProg = worldDir.resolve("ftbquests/" + partyUuid + ".snbt");
        Files.createDirectories(ftbProg.getParent());
        Files.writeString(ftbProg, """
                {
                  uuid: "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
                  name: "Steve's Party"
                  task_progress: {
                    "T_COAL": 3L
                  }
                  completed: {
                    "T_STEEL": true
                    "Q_STEEL": 1700000000L
                  }
                }
                """);

        Path bqProg = worldDir.resolve("betterquesting/QuestProgress.json");
        Files.createDirectories(bqProg.getParent());
        Files.writeString(bqProg, """
                {
                  "questProgress:9": {
                    "0:10": {
                      "questID:3": 7,
                      "completed:9": {
                        "0:10": { "uuid:8": "11111111-2222-3333-4444-555555555555", "timestamp:4": 1700000000 }
                      }
                    }
                  }
                }
                """);

        String out = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, "Steve", "", "all", 25);
        assertTrue(out.contains("First Steel"));
        assertTrue(out.contains("Q_STEEL"));
        assertFalse(out.contains("(id: T_STEEL)"), "Task ID should not duplicate quest entry");
        assertTrue(out.contains("Coal Generator"));
        assertTrue(out.contains("Brass Age"));
        assertTrue(out.contains("Completed: 1 / 3"));

        // Path traversal rejected
        assertTrue(QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, "../secret", "", "completed", 10).contains("invalid player"));
        // Null worldDir handled cleanly
        assertTrue(QuestAndPackInspector.inspectCompletedQuests(gameDir, null, "Steve", "", "completed", 10).contains("unavailable"));
    }

    @Test
    void resolvesBqQuestIdHighLowAndNeverMislabelsNbtEntryKey2Colon10() throws Exception {
        String playerUuid = "8033af20-102c-40cf-a108-a624d2829d42";
        String playerUuidNoDash = "8033af20102c40cfa108a624d2829d42";
        long qHigh = 0x123456789ABCDEF0L;
        long qLow = 0x0FEDCBA987654321L;

        // Quest definition stored at key "0:10" using questIDHigh:4 + questIDLow:4 and .lang key
        Path bqDef = gameDir.resolve("config/betterquesting/DefaultQuests.json");
        Files.createDirectories(bqDef.getParent());
        Files.writeString(bqDef, """
                {
                  "questDatabase:9": {
                    "0:10": {
                      "questIDHigh:4": 1311768467463790320,
                      "questIDLow:4": 1147797409030816545,
                      "properties:10": {
                        "betterquesting:10": {
                          "name:8": "gtnh.quest.steam_boiler.name",
                          "desc:8": "gtnh.quest.steam_boiler.desc"
                        }
                      },
                      "tasks:9": { "0:10": { "id:8": "gregtech:gt.blockmachines" } }
                    }
                  },
                  "questLines:9": {
                    "0:10": {
                      "properties:10": {
                        "betterquesting:10": { "name:8": "§6Tier 0.5 - Steam" }
                      },
                      "quests:9": {
                        "0:10": {
                          "idHigh:4": 1311768467463790320,
                          "idLow:4": 1147797409030816545
                        }
                      }
                    }
                  }
                }
                """);

        // Verify signed long constants match literals in JSON
        assertEquals(1311768467463790320L, qHigh);
        assertEquals(1147797409030816545L, qLow);

        Path langFile = gameDir.resolve("config/betterquesting/resources/assets/gtnh/lang/en_US.lang");
        Files.createDirectories(langFile.getParent());
        Files.writeString(langFile, """
                # Better Questing localization
                gtnh.quest.steam_boiler.name=§aSmall Coal Boiler
                gtnh.quest.steam_boiler.desc=Your first steam generator.
                """);

        Path worldDir = gameDir.resolve("saves/BqWorld");
        Path bqProg = worldDir.resolve("betterquesting/QuestProgress.json");
        Files.createDirectories(bqProg.getParent());
        // Progress entry sits under NBT list key "2:10" (NOT Chapter 2, Quest 10!)
        // Also includes an orphan raw "2:10" entry with no questID fields to ensure it is never mislabeled.
        Files.writeString(bqProg, """
                {
                  "questProgress:9": {
                    "2:10": {
                      "questIDHigh:4": 1311768467463790320,
                      "questIDLow:4": 1147797409030816545,
                      "completed:9": {
                        "0:10": { "uuid:8": "8033af20-102c-40cf-a108-a624d2829d42", "timestamp:4": 1700000000 }
                      }
                    },
                    "3:10": {
                      "completed:9": {
                        "0:10": { "uuid:8": "8033af20102c40cfa108a624d2829d42", "timestamp:4": 1700000001 }
                      }
                    }
                  }
                }
                """);

        Path nameCache = worldDir.resolve("betterquesting/NameCache.json");
        Files.writeString(nameCache, """
                {
                  "nameCache:9": {
                    "0:10": {
                      "UUID:8": "8033af20-102c-40cf-a108-a624d2829d42",
                      "Name:8": "AliceBuilder"
                    }
                  }
                }
                """);

        // 6-arg overload resolves username from NameCache.json
        String out = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, playerUuidNoDash, "", "all", 25);
        assertTrue(out.contains("AliceBuilder"), "Expected username from NameCache.json, got:\n" + out);
        assertTrue(out.contains("Small Coal Boiler"), "Expected .lang-resolved quest title, got:\n" + out);
        assertTrue(out.contains("Tier 0.5 - Steam"), "Expected QuestLine chapter name, got:\n" + out);
        assertFalse(out.contains("2:10"), "NBT entry key 2:10 must never appear as quest ID/label:\n" + out);
        assertFalse(out.contains("3:10"), "Orphan NBT entry key 3:10 must never appear as quest ID/label:\n" + out);
        assertFalse(out.contains("Chapter 2"), "Must never hallucinate Chapter 2:\n" + out);
        assertFalse(out.contains("§"), "Formatting codes should be stripped:\n" + out);

        // Live player name hint takes priority when provided (even without NameCache or with different cached name)
        String hinted = QuestAndPackInspector.inspectCompletedQuests(
                gameDir, worldDir, playerUuid, "LiveAlice", "", "completed", 25);
        assertTrue(hinted.contains("Progress: LiveAlice ["), "Expected live player name hint prominently, got:\n" + hinted);
        assertFalse(hinted.contains("Progress: 8033af20"), "Must never print bare UUID when hint is known:\n" + hinted);

        // Unmatched player lookup by UUID still displays NameCache.json username instead of bare UUID
        String missingUuid = "99999999-8888-7777-6666-555555555555";
        Files.writeString(nameCache, """
                {
                  "nameCache:9": {
                    "0:10": { "UUID:8": "8033af20-102c-40cf-a108-a624d2829d42", "Name:8": "AliceBuilder" },
                    "1:10": { "UUID:8": "99999999-8888-7777-6666-555555555555", "Name:8": "BobNoProgress" }
                  }
                }
                """);
        String unmatched = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, missingUuid, "", "completed", 25);
        assertTrue(unmatched.contains("BobNoProgress [" + missingUuid + "]"),
                "Unmatched message should show NameCache username instead of bare UUID, got:\n" + unmatched);

        // inspect_quests also resolves .lang + QuestLine chapters
        String searchOut = QuestAndPackInspector.inspectQuests(gameDir, "Boiler", 10);
        assertTrue(searchOut.contains("Small Coal Boiler"));
        assertTrue(searchOut.contains("Tier 0.5 - Steam"));
    }

    @Test
    void resolvesSplitBquQuestsBase64AndQuestLines() throws Exception {
        java.util.UUID qUuid = new java.util.UUID(0L, 42L);
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(new byte[16]);
        bb.putLong(qUuid.getMostSignificantBits());
        bb.putLong(qUuid.getLeastSignificantBits());
        String b64Url = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bb.array());

        Path splitQuest = gameDir.resolve("config/betterquesting/DefaultQuests/Quests/StoneAge/PunchTree-" + b64Url + "==.json");
        Files.createDirectories(splitQuest.getParent());
        Files.writeString(splitQuest, """
                {
                  "questID:8": "%s==",
                  "properties:10": {
                    "betterquesting:10": {
                      "name:8": "",
                      "desc:8": ""
                    }
                  },
                  "tasks:9": { "0:10": { "id:8": "minecraft:oak_log" } }
                }
                """.formatted(b64Url));

        Path splitLine = gameDir.resolve("config/betterquesting/DefaultQuests/QuestLines/Tier0-" + b64Url + "==/QuestLine.json");
        Files.createDirectories(splitLine.getParent());
        Files.writeString(splitLine, """
                {
                  "lineID:8": "%s==",
                  "properties:10": {
                    "betterquesting:10": { "name:8": "Stone Age Chapter" }
                  },
                  "quests:9": {
                    "0:10": { "id:8": "%s==" }
                  }
                }
                """.formatted(b64Url, b64Url));

        Path bqLang = gameDir.resolve("config/betterquesting/resources/assets/betterquesting/lang/en_us.lang");
        Files.createDirectories(bqLang.getParent());
        Files.writeString(bqLang,
                "betterquesting.quest." + b64Url + ".name=Punch Your First Tree\n"
                        + "betterquesting.quest." + b64Url + ".desc=Collect oak logs.\n");

        Path worldDir = gameDir.resolve("saves/SplitWorld");
        Path splitProg = worldDir.resolve("betterquesting/QuestProgress/2-10.json");
        Files.createDirectories(splitProg.getParent());
        // Cross-format match: quest definition uses Base64 questID:8, progress uses questIDHigh:4 + questIDLow:4 (0, 42)
        Files.writeString(splitProg, """
                {
                  "questIDHigh:4": 0,
                  "questIDLow:4": 42,
                  "completed:9": {
                    "0:10": { "uuid:8": "8033af20-102c-40cf-a108-a624d2829d42", "timestamp:4": 1700000010 }
                  }
                }
                """);

        String out = QuestAndPackInspector.inspectCompletedQuests(
                gameDir, worldDir, "8033af20-102c-40cf-a108-a624d2829d42", "Steve", "", "completed", 25);
        assertTrue(out.contains("Steve ["), "Expected live username, got:\n" + out);
        assertTrue(out.contains("Punch Your First Tree"), "Expected Base64 .lang title resolution, got:\n" + out);
        assertTrue(out.contains("Stone Age Chapter"), "Expected split QuestLine chapter name, got:\n" + out);
        assertTrue(out.contains("Completed: 1 / 1"), "QuestLine must not be counted as a quest:\n" + out);
    }

    @Test
    void resolvesModernFtbQuestsLangEnUsSnbtAndItemObjects() throws Exception {
        Path chapter = gameDir.resolve("config/ftbquests/quests/chapters/getting_started.snbt");
        Files.createDirectories(chapter.getParent());
        Files.writeString(chapter, """
                {
                  id: "00000000000000A1"
                  quests: [
                    {
                      id: "44A5523F7A909209"
                      tasks: [
                        {
                          id: "1122334455667788"
                          title: "Task Only Title"
                          item: { count: 1, id: "minecraft:oak_log" }
                          type: "item"
                        }
                      ]
                    }
                  ]
                }
                """);

        Path lang = gameDir.resolve("config/ftbquests/quests/lang/en_us.snbt");
        Files.createDirectories(lang.getParent());
        Files.writeString(lang, """
                {
                  // Modern FTB Quests 2100+ localization format
                  "chapter.00000000000000A1.title": "&6Early Progression"
                  "quest.44A5523F7A909209.title": "&aPunch a Tree"
                  "quest.44A5523F7A909209.quest_subtitle": "Start your journey"
                  "quest.44A5523F7A909209.quest_desc": [
                    "Gather some oak logs.",
                    "Then craft planks."
                  ]
                }
                """);

        Path worldDir = gameDir.resolve("saves/FtbModernWorld");
        String playerUuid = "8033af20-102c-40cf-a108-a624d2829d42";
        Path ftbProg = worldDir.resolve("ftbquests/" + playerUuid + ".snbt");
        Files.createDirectories(ftbProg.getParent());
        Files.writeString(ftbProg, """
                {
                  uuid: "8033af20-102c-40cf-a108-a624d2829d42"
                  completed: {
                    "44A5523F7A909209": 1700000000L
                  }
                }
                """);

        String inspectOut = QuestAndPackInspector.inspectQuests(gameDir, "oak_log", 10);
        assertTrue(inspectOut.contains("Early Progression"), "Expected chapter title from lang/en_us.snbt, got:\n" + inspectOut);
        assertTrue(inspectOut.contains("Punch a Tree"), "Expected quest title from lang/en_us.snbt (not task title), got:\n" + inspectOut);
        assertFalse(inspectOut.contains("Task Only Title"), "Quest title must not fall back to nested task title when lang title exists:\n" + inspectOut);
        assertTrue(inspectOut.contains("Start your journey"), "Expected quest_subtitle from lang/en_us.snbt, got:\n" + inspectOut);
        assertTrue(inspectOut.contains("Gather some oak logs."), "Expected quest_desc from lang/en_us.snbt, got:\n" + inspectOut);

        String compOut = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, playerUuid, "Alex", "", "completed", 25);
        assertTrue(compOut.contains("Alex ["), "Expected live username in FTB progress, got:\n" + compOut);
        assertTrue(compOut.contains("Early Progression"), "Expected FTB chapter title, got:\n" + compOut);
        assertTrue(compOut.contains("Punch a Tree"), "Expected FTB quest title, got:\n" + compOut);
        assertTrue(compOut.contains("minecraft:oak_log"), "Expected structured item object id, got:\n" + compOut);
    }

    @Test
    void resolvesWorldDirBqDatabaseSiblingQuestLineEntriesAndTaskIdIsolation() throws Exception {
        // World-only Better Questing QuestDatabase.json + split QuestLines sibling entry without properties:10
        Path worldDir = gameDir.resolve("saves/WorldOnlyBq");
        Path worldDb = worldDir.resolve("betterquesting/QuestDatabase.json");
        Files.createDirectories(worldDb.getParent());
        Files.writeString(worldDb, """
                {
                  "questDatabase:9": {
                    "0:10": {
                      "questIDHigh:4": 0,
                      "questIDLow:4": 99,
                      "properties:10": { "betterquesting:10": { "name:8": "LV Machine Hull" } }
                    }
                  }
                }
                """);
        Path lineMeta = worldDir.resolve("betterquesting/DefaultQuests/QuestLines/Tier1LV/QuestLine.json");
        Files.createDirectories(lineMeta.getParent());
        Files.writeString(lineMeta, """
                {
                  "lineIDHigh:4": 0,
                  "lineIDLow:4": 5,
                  "properties:10": { "betterquesting:10": { "name:8": "Tier 1 - LV" } }
                }
                """);
        Path lineSibling = worldDir.resolve("betterquesting/DefaultQuests/QuestLines/Tier1LV/HullEntry.json");
        Files.writeString(lineSibling, """
                {
                  "idHigh:4": 0,
                  "idLow:4": 99
                }
                """);
        Path worldProg = worldDir.resolve("betterquesting/QuestProgress.json");
        Files.writeString(worldProg, """
                {
                  "questProgress:9": {
                    "2:10": {
                      "questIDHigh:4": 0,
                      "questIDLow:4": 99,
                      "completed:9": {
                        "0:10": { "uuid:8": "8033af20-102c-40cf-a108-a624d2829d42", "timestamp:4": 1700000020 }
                      }
                    }
                  }
                }
                """);

        String out = QuestAndPackInspector.inspectCompletedQuests(
                gameDir, worldDir, "8033af20-102c-40cf-a108-a624d2829d42", "Jordan", "", "completed", 25);
        assertTrue(out.contains("Jordan ["), "Expected live username, got:\n" + out);
        assertTrue(out.contains("LV Machine Hull"), "Expected world-dir QuestDatabase title, got:\n" + out);
        assertTrue(out.contains("Tier 1 - LV"), "Expected split QuestLines sibling chapter name, got:\n" + out);
        assertFalse(out.contains("2:10"), "Must never leak NBT list entry key 2:10:\n" + out);

        // FTB Quests task where item: { id: "minecraft:diamond" } precedes task id: "T_REAL"
        Path chapter = gameDir.resolve("config/ftbquests/quests/chapters/task_order.snbt");
        Files.createDirectories(chapter.getParent());
        Files.writeString(chapter, """
                {
                  id: "C_ORD"
                  title: "Task Order Chapter"
                  quests: [
                    {
                      id: "Q_ORD"
                      title: "Diamond Check"
                      tasks: [
                        {
                          item: { count: 1, id: "minecraft:diamond" }
                          id: "T_REAL"
                          type: "item"
                        }
                      ]
                    }
                  ]
                }
                """);
        Path ftbProg = worldDir.resolve("ftbquests/8033af20-102c-40cf-a108-a624d2829d42.snbt");
        Files.createDirectories(ftbProg.getParent());
        Files.writeString(ftbProg, """
                {
                  uuid: "8033af20-102c-40cf-a108-a624d2829d42"
                  task_progress: {
                    "T_REAL": 1L
                  }
                  completed: {
                    "T_REAL": true
                  }
                }
                """);
        String ftbOut = QuestAndPackInspector.inspectCompletedQuests(
                gameDir, worldDir, "8033af20-102c-40cf-a108-a624d2829d42", "Jordan", "", "all", 25);
        assertTrue(ftbOut.contains("Diamond Check"), "Expected task_progress T_REAL to resolve to Diamond Check:\n" + ftbOut);
        assertFalse(ftbOut.contains("(id: T_REAL)"), "Real task id T_REAL must be filtered from completed quests:\n" + ftbOut);
    }
}
