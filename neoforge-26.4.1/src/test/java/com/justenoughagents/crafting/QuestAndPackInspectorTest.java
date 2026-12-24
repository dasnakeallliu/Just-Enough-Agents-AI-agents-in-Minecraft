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
    void handlesBetterQuestingNbtKey2Colon10WithoutMislabeling() throws Exception {
        // Explicit questID:3 inside map key "2:10" must resolve to real title & chapter
        Path bqDef = gameDir.resolve("config/betterquesting/DefaultQuests.json");
        Files.createDirectories(bqDef.getParent());
        Files.writeString(bqDef, """
                {
                  "questDatabase:9": {
                    "0:10": {
                      "questID:3": 42,
                      "properties:10": {
                        "betterquesting:10": {
                          "name:8": "Steam Boiler",
                          "desc:8": "Build your first bronze boiler."
                        }
                      },
                      "tasks:9": { "0:10": { "id:8": "minecraft:furnace" } }
                    }
                  },
                  "questLines:9": {
                    "0:10": {
                      "lineID:3": 1,
                      "properties:10": { "betterquesting:10": { "name:8": "Tier 0.5 - Steam" } },
                      "quests:9": { "0:10": { "id:3": 42 } }
                    }
                  }
                }
                """);

        Path worldDir = gameDir.resolve("saves/BqNbtWorld");
        String undashedUuid = "8033af20102c40cfa108a624d2829d42";
        Path bqProg = worldDir.resolve("betterquesting/QuestProgress.json");
        Files.createDirectories(bqProg.getParent());
        Files.writeString(bqProg, """
                {
                  "questProgress:9": {
                    "2:10": {
                      "questID:3": 42,
                      "completed:9": {
                        "0:10": { "uuid:8": "8033af20102c40cfa108a624d2829d42", "timestamp:4": 1700000000 }
                      }
                    },
                    "5:10": {
                      "completed:9": {
                        "0:10": { "uuid:8": "8033af20-102c-40cf-a108-a624d2829d42", "timestamp:4": 1700000001 }
                      }
                    }
                  }
                }
                """);

        // NameCache.json resolves player username without usercache.json
        Files.writeString(worldDir.resolve("betterquesting/NameCache.json"), """
                {
                  "nameCache:9": {
                    "0:10": {
                      "uuid:8": "8033af20-102c-40cf-a108-a624d2829d42",
                      "name:8": "AlexBuilder"
                    }
                  }
                }
                """);

        String out = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, undashedUuid, "", "completed", 25);
        assertTrue(out.contains("AlexBuilder [" + undashedUuid + "]"), "Expected NameCache username prominently: " + out);
        assertTrue(out.contains("[Tier 0.5 - Steam] Steam Boiler (id: 42)"), "Expected resolved chapter & title: " + out);
        assertFalse(out.contains("#2:10"), "Must not emit #2:10: " + out);
        assertFalse(out.contains("Quest #2:10"), "Must not emit Quest #2:10: " + out);
        assertFalse(out.contains("Chapter 2"), "Must not mislabel NBT key as Chapter 2: " + out);
        assertFalse(out.contains("#5:10"), "Must not emit #5:10: " + out);
        assertFalse(out.contains("Chapter 5"), "Must not mislabel orphaned NBT key as Chapter 5: " + out);
        assertTrue(out.contains("Unresolved Better Questing entry (missing questID; NBT list index 5)"), out);
    }

    @Test
    void matchesLegacy2Colon10WhenBothDefinitionAndProgressLackQuestId() throws Exception {
        Path bqDef = gameDir.resolve("config/betterquesting/DefaultQuests.json");
        Files.createDirectories(bqDef.getParent());
        Files.writeString(bqDef, """
                {
                  "questDatabase:9": {
                    "2:10": {
                      "properties:10": {
                        "betterquesting:10": { "name:8": "Legacy Flint Tools", "desc:8": "Knap flint." }
                      }
                    }
                  }
                }
                """);
        Path worldDir = gameDir.resolve("saves/LegacyBq");
        Path bqProg = worldDir.resolve("betterquesting/QuestProgress.json");
        Files.createDirectories(bqProg.getParent());
        Files.writeString(bqProg, """
                {
                  "questProgress:9": {
                    "2:10": {
                      "completed:9": {
                        "0:10": { "uuid:8": "8033af20102c40cfa108a624d2829d42" }
                      }
                    }
                  }
                }
                """);

        // Live player name hint resolves bare UUID with no NameCache.json or usercache.json
        String out = QuestAndPackInspector.inspectCompletedQuests(
                gameDir, worldDir, "8033af20102c40cfa108a624d2829d42", "", "completed", 25, "LivePlayer"
        );
        assertTrue(out.contains("LivePlayer [8033af20102c40cfa108a624d2829d42]"), out);
        assertTrue(out.contains("Legacy Flint Tools"), out);
        assertFalse(out.contains("2:10"), "Must not expose raw NBT key 2:10: " + out);
        assertFalse(out.contains("Chapter 2"), out);
    }

    @Test
    void resolvesBquQuestIdHighLowSplitFilesQuestLinesLangAndBase64() throws Exception {
        long high = 0x0123456789abcdefL;
        long low = 0xfedcba9876543210L;
        java.util.UUID qUuid = new java.util.UUID(high, low);
        byte[] bytes = java.nio.ByteBuffer.allocate(16).putLong(high).putLong(low).array();
        String b64Url = java.util.Base64.getUrlEncoder().encodeToString(bytes);

        // Split quest in DefaultQuests/Quests/
        Path splitQuest = gameDir.resolve("config/betterquesting/DefaultQuests/Quests/Tier0/OakLog-" + b64Url + ".json");
        Files.createDirectories(splitQuest.getParent());
        Files.writeString(splitQuest, """
                {
                  "questIDHigh:4": %d,
                  "questIDLow:4": %d,
                  "properties:10": {
                    "betterquesting:10": {
                      "name:8": "gtnh.quest.oak.name",
                      "desc:8": "gtnh.quest.oak.desc"
                    }
                  },
                  "tasks:9": { "0:10": { "id:8": "minecraft:oak_log" } }
                }
                """.formatted(high, low));

        // Split quest line in DefaultQuests/QuestLines/ referencing quest by Base64 id:8
        Path splitLine = gameDir.resolve("config/betterquesting/DefaultQuests/QuestLines/StoneAge-Line1.json");
        Files.createDirectories(splitLine.getParent());
        Files.writeString(splitLine, """
                {
                  "lineID:3": 0,
                  "properties:10": {
                    "betterquesting:10": { "name:8": "gtnh.line.stone.name" }
                  },
                  "quests:9": {
                    "0:10": { "id:8": "%s" }
                  }
                }
                """.formatted(b64Url));

        // Localization .lang file under config/betterquesting/resources/
        Path langFile = gameDir.resolve("config/betterquesting/resources/gtnh/lang/en_US.lang");
        Files.createDirectories(langFile.getParent());
        Files.writeString(langFile, """
                # GTNH BQU lang
                gtnh.line.stone.name=§aTier 0 - Stone Age
                gtnh.quest.oak.name=&6Punch a Tree
                gtnh.quest.oak.desc=Collect oak logs to begin.
                """);

        // Split QuestProgress file using Base64 questID:8 and world-level QuestDatabase test
        Path worldDir = gameDir.resolve("saves/BquWorld");
        Path splitProg = worldDir.resolve("betterquesting/QuestProgress/OakLog.json");
        Files.createDirectories(splitProg.getParent());
        Files.writeString(splitProg, """
                {
                  "questID:8": "%s",
                  "completed:9": {
                    "0:10": { "uuid:8": "8033af20-102c-40cf-a108-a624d2829d42" }
                  }
                }
                """.formatted(b64Url));

        // Also test a quest stored in <worldDir>/betterquesting/QuestDatabase.json with array completeUsers
        long high2 = 0x1111222233334444L;
        long low2 = 0x5555666677778888L;
        Files.writeString(worldDir.resolve("betterquesting/QuestDatabase.json"), """
                {
                  "questDatabase:9": {
                    "0:10": {
                      "questIDHigh:4": %d,
                      "questIDLow:4": %d,
                      "properties:10": {
                        "betterquesting:10": { "name:8": "World DB Quest", "desc:8": "From world DB." }
                      }
                    }
                  }
                }
                """.formatted(high2, low2));
        Files.writeString(worldDir.resolve("betterquesting/QuestProgress/WorldDbProg.json"), """
                {
                  "questIDHigh:4": %d,
                  "questIDLow:4": %d,
                  "tasks:9": [
                    {
                      "completeUsers:9": ["8033af20102c40cfa108a624d2829d42"]
                    }
                  ]
                }
                """.formatted(high2, low2));

        // Also test Base64URL filename containing '-' inside the 22-char payload + JsonArray tasks:9 in definition
        long high3 = 0xfefdfcfbfaf9f8f7L;
        long low3 = 0xf6f5f4f3f2f1f0efL;
        byte[] bytes3 = java.nio.ByteBuffer.allocate(16).putLong(high3).putLong(low3).array();
        String b64UrlWithHyphen = java.util.Base64.getUrlEncoder().encodeToString(bytes3);
        assertTrue(b64UrlWithHyphen.contains("-"), "Test fixture Base64URL payload should contain '-': " + b64UrlWithHyphen);
        Path siblingQuest = gameDir.resolve("config/betterquesting/DefaultQuests/Quests/Tier1/BronzePlate-" + b64UrlWithHyphen + ".json");
        Files.createDirectories(siblingQuest.getParent());
        Files.writeString(siblingQuest, """
                {
                  "questIDHigh:4": %d,
                  "questIDLow:4": %d,
                  "properties:10": {
                    "betterquesting:10": { "name:8": "Bronze Plating", "desc:8": "Forge bronze plates." }
                  },
                  "tasks:9": [{ "id:8": "minecraft:copper_ingot" }]
                }
                """.formatted(high3, low3));
        Path lineFolder = gameDir.resolve("config/betterquesting/DefaultQuests/QuestLines/Tier1LV");
        Files.createDirectories(lineFolder);
        Files.writeString(lineFolder.resolve("QuestLine.json"), """
                {
                  "lineIDHigh:4": 1,
                  "lineIDLow:4": 2,
                  "properties:10": {
                    "betterquesting:10": { "name:8": "gtnh.line.lv.name" }
                  }
                }
                """);
        Files.writeString(lineFolder.resolve("BronzePlate-" + b64UrlWithHyphen + ".json"), "{}");
        Files.writeString(langFile, Files.readString(langFile) + "\ngtnh.line.lv.name=Tier 1 - LV\n");

        // inspectQuests should resolve .lang titles & QuestLines chapter and NOT treat QuestLine as a quest
        String overview = QuestAndPackInspector.inspectQuests(gameDir, "", 10);
        assertTrue(overview.contains("Tier 0 - Stone Age"), overview);
        assertTrue(overview.contains("Tier 1 - LV"), overview);
        assertTrue(overview.contains("Detected 2 quest(s)"), "QuestLine/sibling must not be counted as quests: " + overview);

        String lvHit = QuestAndPackInspector.inspectQuests(gameDir, "Bronze Plating", 10);
        assertTrue(lvHit.contains("[Better Questing | Tier 1 - LV] Bronze Plating"), lvHit);
        assertTrue(lvHit.contains("minecraft:copper_ingot"), lvHit);

        String searchHit = QuestAndPackInspector.inspectQuests(gameDir, "Punch a Tree", 10);
        assertTrue(searchHit.contains("Tier 0 - Stone Age"), searchHit);
        assertTrue(searchHit.contains("Collect oak logs"), searchHit);

        // inspectCompletedQuests resolves both Base64 questID:8 <-> questIDHigh/Low and live hint over stale usercache
        Files.writeString(gameDir.resolve("usercache.json"),
                "[{\"name\":\"OldName\",\"uuid\":\"8033af20-102c-40cf-a108-a624d2829d42\"}]");
        String progress = QuestAndPackInspector.inspectCompletedQuests(
                gameDir, worldDir, "8033af20102c40cfa108a624d2829d42", "", "all", 25, "FreshName"
        );
        assertTrue(progress.contains("FreshName [8033af20102c40cfa108a624d2829d42]"), progress);
        assertTrue(progress.contains("[Tier 0 - Stone Age] Punch a Tree (id: " + qUuid + ")"), progress);
        assertTrue(progress.contains("World DB Quest"), progress);
        assertTrue(progress.contains("Completed: 1 / 3"), progress);
        assertTrue(progress.contains("In Progress: 1"), progress);
    }

    @Test
    void resolvesModernFtbQuestsLangEnUsSnbtAndFtbTeamsNames() throws Exception {
        // Chapter SNBT with NO inline title/desc (modern FTB Quests 2100+ style) and object item format
        Path chapterFile = gameDir.resolve("config/ftbquests/quests/chapters/getting_started.snbt");
        Files.createDirectories(chapterFile.getParent());
        Files.writeString(chapterFile, """
                {
                  icon: { id: "minecraft:book" }
                  id: "0000000000000001"
                  quests: [
                    {
                      id: "44A5523F7A909209"
                      tasks: [
                        {
                          id: "1122334455667788"
                          item: { count: 1, id: "mekanism:ingot_steel" }
                          type: "item"
                        }
                      ]
                    }
                  ]
                }
                """);

        Path langFile = gameDir.resolve("config/ftbquests/quests/lang/en_us.snbt");
        Files.createDirectories(langFile.getParent());
        Files.writeString(langFile, """
                {
                  // Chapter and quest localizations
                  "chapter.0000000000000001.title": "&bIndustrial Dawn"
                  quest.44A5523F7A909209.title: "Forged Steel"
                  "quest.44A5523F7A909209.quest_subtitle": "Metallurgic Infuser"
                  "quest.44A5523F7A909209.quest_desc": [
                    "Infuse iron with coal [JEI] to produce steel.",
                    "",
                    "Unlocks Tier 2 machines."
                  ]
                }
                """);

        // inspectQuests picks up lang/en_us.snbt
        String hit = QuestAndPackInspector.inspectQuests(gameDir, "Forged Steel", 10);
        assertTrue(hit.contains("Industrial Dawn"), hit);
        assertTrue(hit.contains("Forged Steel"), hit);
        assertTrue(hit.contains("Metallurgic Infuser"), hit);
        assertTrue(hit.contains("mekanism:ingot_steel"), hit);
        assertTrue(hit.contains("[JEI]"), hit);

        // Progress resolved with FTB Teams player_name / display_name and NO usercache.json
        Path worldDir = gameDir.resolve("saves/FtbLangWorld");
        String playerUuid = "22222222-3333-4444-5555-666666666666";
        Path teamFile = worldDir.resolve("ftbteams/player/" + playerUuid + ".snbt");
        Files.createDirectories(teamFile.getParent());
        Files.writeString(teamFile, """
                {
                  id: "22222222-3333-4444-5555-666666666666"
                  type: "player"
                  properties: {
                    "ftbteams:display_name": "TeamAlex"
                  }
                }
                """);
        Path ftbProg = worldDir.resolve("ftbquests/" + playerUuid + ".snbt");
        Files.createDirectories(ftbProg.getParent());
        Files.writeString(ftbProg, """
                {
                  uuid: "22222222-3333-4444-5555-666666666666"
                  completed: {
                    "1122334455667788": true
                    "44A5523F7A909209": 1700000000L
                  }
                }
                """);

        String out = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, playerUuid, "", "completed", 25);
        assertTrue(out.contains("TeamAlex [" + playerUuid + "]"), out);
        assertTrue(out.contains("[Industrial Dawn] Forged Steel (id: 44A5523F7A909209)"), out);
        assertFalse(out.contains("1122334455667788"), "Task ID should not be duplicated as quest: " + out);
    }

    @Test
    void handlesVerifierEdgeCasesUnmatchedNameCacheArrayCompletedAndZeroHighUuid() throws Exception {
        // 1. questID:3 = 42 in DefaultQuests.json matches questIDHigh:4 = 0, questIDLow:4 = 42 in QuestProgress.json
        // 2. completed:9 serialized as a JsonArray
        Path bqDef = gameDir.resolve("config/betterquesting/DefaultQuests.json");
        Files.createDirectories(bqDef.getParent());
        Files.writeString(bqDef, """
                {
                  "questDatabase:9": {
                    "0:10": {
                      "questID:3": 42,
                      "properties:10": { "betterquesting:10": { "name:8": "Boiler Upgrade", "desc:8": "Upgrade boiler." } }
                    }
                  }
                }
                """);
        Path worldDir = gameDir.resolve("saves/EdgeWorld");
        String playerUuid = "99998888777766665555444433332222";
        String unmatchedUuid = "12341234123412341234123412341234";
        Files.createDirectories(worldDir.resolve("betterquesting"));
        Files.writeString(worldDir.resolve("betterquesting/NameCache.json"), """
                {
                  "nameCache:9": [
                    { "uuid:8": "99998888-7777-6666-5555-444433332222", "name:8": "ArrayPlayer" },
                    { "uuid:8": "12341234-1234-1234-1234-123412341234", "name:8": "CachedGhost" }
                  ]
                }
                """);
        Files.writeString(worldDir.resolve("betterquesting/QuestProgress.json"), """
                {
                  "questProgress:9": {
                    "0:10": {
                      "questIDHigh:4": 0,
                      "questIDLow:4": 42,
                      "completed:9": [
                        { "uuid:8": "99998888777766665555444433332222", "timestamp:4": 1700000000 }
                      ]
                    }
                  }
                }
                """);

        String matched = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, playerUuid, "", "completed", 25);
        assertTrue(matched.contains("ArrayPlayer [" + playerUuid + "]"), matched);
        assertTrue(matched.contains("Boiler Upgrade"), matched);

        // 3. Unmatched player message resolves UUID via NameCache.json even when live hint is blank
        String unmatched = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, unmatchedUuid, "", "completed", 25);
        assertTrue(unmatched.contains("CachedGhost [" + unmatchedUuid + "]"), unmatched);
        assertFalse(unmatched.contains("player '" + unmatchedUuid + "'"), unmatched);
    }
}
