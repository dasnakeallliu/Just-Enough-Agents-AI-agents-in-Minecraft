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
    void neverMislabeledNbtListKey2Colon10AndResolvesNameCacheAndLiveHint() throws Exception {
        Path worldDir = gameDir.resolve("saves/GtnhWorld");
        String rawUuid = "8033af20102c40cfa108a624d2829d42";
        String dashedUuid = "8033af20-102c-40cf-a108-a624d2829d42";

        Path nameCache = worldDir.resolve("betterquesting/NameCache.json");
        Files.createDirectories(nameCache.getParent());
        Files.writeString(nameCache, """
                {
                  "nameCache:9": {
                    "0:10": {
                      "name:8": "Okita",
                      "uuid:8": "%s"
                    }
                  }
                }
                """.formatted(dashedUuid));

        // Progress entry literally has ONLY NBT list entry key "2:10" and no questID fields
        Path bqProg = worldDir.resolve("betterquesting/QuestProgress.json");
        Files.writeString(bqProg, """
                {
                  "questProgress:9": {
                    "2:10": {
                      "completed:9": {
                        "0:10": { "uuid:8": "%s", "timestamp:4": 1700000000 }
                      }
                    }
                  }
                }
                """.formatted(dashedUuid));

        // NameCache.json resolves player username without usercache.json
        String out = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, rawUuid, "", "completed", 25);
        assertTrue(out.contains("Okita [" + rawUuid + "]"), "Expected NameCache username, got: " + out);
        assertFalse(out.contains("Quest #2:10"));
        assertFalse(out.contains("#2:10"));
        assertFalse(out.toLowerCase().contains("chapter 2"));
        assertTrue(out.contains("Unresolved quest title"));
        assertTrue(out.contains("Completed: 1"));

        // Live player name hint takes priority over stale NameCache.json entry
        String withHint = QuestAndPackInspector.inspectCompletedQuests(
                gameDir, worldDir, rawUuid, "LivePlayerName", "", "completed", 25);
        assertTrue(withHint.contains("LivePlayerName [" + rawUuid + "]"), "Expected live player hint, got: " + withHint);

        // Live player name hint works even when NameCache.json and usercache.json do not exist
        Files.deleteIfExists(nameCache);
        String hintOnly = QuestAndPackInspector.inspectCompletedQuests(
                gameDir, worldDir, rawUuid, "FreshUser", "", "completed", 25);
        assertTrue(hintOnly.contains("FreshUser [" + rawUuid + "]"), "Expected hint-only username, got: " + hintOnly);
    }

    @Test
    void resolvesQuestIdHighLowUnderNbtListKey2Colon10AndQuestLines() throws Exception {
        long high = 0x1122334455667788L;
        long low = 0x0011223344556677L;
        String dashedUuid = "8033af20-102c-40cf-a108-a624d2829d42";
        String rawUuid = "8033af20102c40cfa108a624d2829d42";

        Path bqDef = gameDir.resolve("config/betterquesting/DefaultQuests.json");
        Files.createDirectories(bqDef.getParent());
        Files.writeString(bqDef, """
                {
                  "questDatabase:9": {
                    "2:10": {
                      "questIDHigh:4": %d,
                      "questIDLow:4": %d,
                      "properties:10": {
                        "betterquesting:10": {
                          "name:8": "&aBronze Blast Furnace",
                          "desc:8": "Build the multiblock furnace."
                        }
                      },
                      "tasks:9": {
                        "0:10": {
                          "requiredItems:9": {
                            "0:10": { "id:8": "gregtech:gt.blockmachines" }
                          }
                        }
                      }
                    }
                  },
                  "questLines:9": {
                    "0:10": {
                      "properties:10": {
                        "betterquesting:10": { "name:8": "Tier 1 - Steam Age" }
                      },
                      "quests:9": {
                        "0:10": {
                          "questIDHigh:4": %d,
                          "questIDLow:4": %d
                        }
                      }
                    }
                  }
                }
                """.formatted(high, low, high, low));

        Path worldDir = gameDir.resolve("saves/BquHighLow");
        Path bqProg = worldDir.resolve("betterquesting/QuestProgress.json");
        Files.createDirectories(bqProg.getParent());
        Files.writeString(bqProg, """
                {
                  "questProgress:9": {
                    "2:10": {
                      "questIDHigh:4": %d,
                      "questIDLow:4": %d,
                      "completed:9": {
                        "0:10": { "uuid:8": "%s", "timestamp:4": 1700000000 }
                      }
                    }
                  }
                }
                """.formatted(high, low, dashedUuid));

        Path nameCache = worldDir.resolve("betterquesting/NameCache.json");
        Files.writeString(nameCache, """
                {
                  "name_cache": [
                    { "lastKnownName:8": "GregTechFan", "uuid:8": "%s" }
                  ]
                }
                """.formatted(dashedUuid));

        String out = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, "GregTechFan", "", "completed", 25);
        assertTrue(out.contains("GregTechFan [" + rawUuid + "]"), "Expected player name, got: " + out);
        assertTrue(out.contains("Tier 1 - Steam Age"), "Expected quest line chapter name, got: " + out);
        assertTrue(out.contains("Bronze Blast Furnace"), "Expected quest title, got: " + out);
        assertTrue(out.contains("gregtech:gt.blockmachines"), "Expected task item, got: " + out);
        assertFalse(out.contains("#2:10"));
        assertFalse(out.toLowerCase().contains("chapter 2"));
    }

    @Test
    void resolvesBquSplitQuestsBase64QuestIdAndLangLocalization() throws Exception {
        long high = 100L;
        long low = 200L;
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.allocate(16).putLong(high).putLong(low);
        String base64Id = java.util.Base64.getEncoder().encodeToString(bb.array());
        String dashedPlayer = "8033af20-102c-40cf-a108-a624d2829d42";
        String rawPlayer = "8033af20102c40cfa108a624d2829d42";

        Path langFile = gameDir.resolve("config/betterquesting/resources/gtnh/lang/en_US.lang");
        Files.createDirectories(langFile.getParent());
        Files.writeString(langFile, """
                # Better Questing localization
                gtnh.questline.tier0.name=Tier 0: Stone Age
                gtnh.quest.pickaxe.name=§6Your First Pickaxe
                gtnh.quest.pickaxe.desc=Craft a wooden pickaxe to begin.
                """);

        Path questLine = gameDir.resolve("config/betterquesting/DefaultQuests/QuestLines/Tier0/QuestLine.json");
        Files.createDirectories(questLine.getParent());
        Files.writeString(questLine, """
                {
                  "properties:10": {
                    "betterquesting:10": { "name:8": "gtnh.questline.tier0.name" }
                  },
                  "quests:9": {
                    "0:10": { "questID:8": "%s" }
                  }
                }
                """.formatted(base64Id));

        Path splitQuest = gameDir.resolve("config/betterquesting/DefaultQuests/Quests/Tier0/FirstPickaxe.json");
        Files.createDirectories(splitQuest.getParent());
        Files.writeString(splitQuest, """
                {
                  "questIDHigh:4": %d,
                  "questIDLow:4": %d,
                  "properties:10": {
                    "betterquesting:10": {
                      "name:8": "gtnh.quest.pickaxe.name",
                      "desc:8": "gtnh.quest.pickaxe.desc"
                    }
                  },
                  "tasks:9": {
                    "0:10": {
                      "requiredItems:9": {
                        "0:10": { "id:8": "minecraft:wooden_pickaxe" }
                      }
                    }
                  }
                }
                """.formatted(high, low));

        Path worldDir = gameDir.resolve("saves/SplitWorld");
        Path splitProg = worldDir.resolve("betterquesting/QuestProgress/0/entry.json");
        Files.createDirectories(splitProg.getParent());
        Files.writeString(splitProg, """
                {
                  "questID:8": "%s",
                  "completed:9": {
                    "0:10": { "uuid:8": "%s", "timestamp:4": 1700000000 }
                  }
                }
                """.formatted(base64Id, dashedPlayer));

        String questSearch = QuestAndPackInspector.inspectQuests(gameDir, "wooden_pickaxe", 10);
        assertTrue(questSearch.contains("Tier 0: Stone Age"), "Expected localized chapter, got: " + questSearch);
        assertTrue(questSearch.contains("Your First Pickaxe"), "Expected localized title, got: " + questSearch);
        assertFalse(questSearch.contains("gtnh.quest.pickaxe.name"));
        assertFalse(questSearch.contains("§6"));

        String progress = QuestAndPackInspector.inspectCompletedQuests(
                gameDir, worldDir, rawPlayer, "Alex", "", "completed", 25);
        assertTrue(progress.contains("Alex [" + rawPlayer + "]"), "Expected player name, got: " + progress);
        assertTrue(progress.contains("Tier 0: Stone Age"), "Expected localized chapter, got: " + progress);
        assertTrue(progress.contains("Your First Pickaxe"), "Expected localized title, got: " + progress);
    }

    @Test
    void resolvesFtbQuestsLangEnUsSnbtInlineIdsAndTeamsDisplayName() throws Exception {
        Path langFile = gameDir.resolve("config/ftbquests/quests/lang/en_us.snbt");
        Files.createDirectories(langFile.getParent());
        Files.writeString(langFile, """
                {
                  chapter.1A2B3C4D.title: "&ePower Generation"
                  quest.DEADBEEF0001.title: "Build a Wind Generator"
                  quest.DEADBEEF0001.quest_subtitle: "Free RF at high Y"
                  quest.DEADBEEF0001.quest_desc: [
                    "Place it high in the sky."
                    "Connect Universal Cables."
                  ]
                  quest.CAFEBABE0002.title: "Solar Array"
                }
                """);

        Path chapterFile = gameDir.resolve("config/ftbquests/quests/chapters/power.snbt");
        Files.createDirectories(chapterFile.getParent());
        Files.writeString(chapterFile, """
                {
                  id: "1A2B3C4D"
                  quests: [
                    { id: "DEADBEEF0001", x: 0.0d, y: 0.0d, tasks: [{ id: "T_WIND", item: { id: "mekanismgenerators:wind_generator", count: 1 } }] }
                    {
                      id: "CAFEBABE0002"
                      title: "{quest.CAFEBABE0002.title}"
                      tasks: [{ id: "T_SOLAR", item: "mekanismgenerators:solar_panel", type: "item" }]
                    }
                  ]
                }
                """);

        String search = QuestAndPackInspector.inspectQuests(gameDir, "wind", 10);
        assertTrue(search.contains("Power Generation"), "Expected lang chapter title, got: " + search);
        assertTrue(search.contains("Build a Wind Generator"), "Expected lang quest title, got: " + search);
        assertTrue(search.contains("Free RF at high Y"), "Expected lang subtitle, got: " + search);
        assertTrue(search.contains("Connect Universal Cables."), "Expected lang multiline desc, got: " + search);
        assertTrue(search.contains("mekanismgenerators:wind_generator"), "Expected object item id, got: " + search);

        String refSearch = QuestAndPackInspector.inspectQuests(gameDir, "solar", 10);
        assertTrue(refSearch.contains("Solar Array"), "Expected {key} lang lookup, got: " + refSearch);

        // World progress with FTB Teams player display name (no usercache.json / no NameCache.json)
        Path worldDir = gameDir.resolve("saves/FtbLangWorld");
        String playerUuid = "99999999-8888-7777-6666-555555555555";
        String rawUuid = "99999999888877776666555555555555";
        Path teamFile = worldDir.resolve("ftbteams/player/" + playerUuid + ".snbt");
        Files.createDirectories(teamFile.getParent());
        Files.writeString(teamFile, """
                {
                  id: "%s"
                  extra: {
                    "ftbteams:display_name": "RedstoneWiz"
                  }
                }
                """.formatted(playerUuid));
        Path ftbProg = worldDir.resolve("ftbquests/" + playerUuid + ".snbt");
        Files.createDirectories(ftbProg.getParent());
        Files.writeString(ftbProg, """
                {
                  uuid: "%s"
                  completed: {
                    "DEADBEEF0001": 1700000000L
                    "T_WIND": true
                  }
                }
                """.formatted(playerUuid));

        String progOut = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, rawUuid, "", "completed", 25);
        assertTrue(progOut.contains("RedstoneWiz [" + playerUuid + "]"), "Expected FTB Teams display name, got: " + progOut);
        assertTrue(progOut.contains("Power Generation"), "Expected lang chapter name, got: " + progOut);
        assertTrue(progOut.contains("Build a Wind Generator"), "Expected lang quest title, got: " + progOut);
        assertFalse(progOut.contains("(id: T_WIND)"));
    }

    @Test
    void resolvesQuestDatabaseAndIntegerIdFallback() throws Exception {
        Path dbFile = gameDir.resolve("config/betterquesting/QuestDatabase.json");
        Files.createDirectories(dbFile.getParent());
        Files.writeString(dbFile, """
                {
                  "questDatabase:9": {
                    "5:10": {
                      "integerID:3": 42,
                      "properties:10": {
                        "betterquesting:10": { "name:8": "Industrial Smelter", "desc:8": "Automate ore smelting." }
                      }
                    }
                  }
                }
                """);
        Path linesFile = gameDir.resolve("config/betterquesting/QuestLines.json");
        Files.writeString(linesFile, """
                {
                  "questLines:9": {
                    "0:10": {
                      "properties:10": { "betterquesting:10": { "name:8": "Automation" } },
                      "quests:9": {
                        "0:10": { "id:3": 42 }
                      }
                    }
                  }
                }
                """);

        Path worldDir = gameDir.resolve("saves/IntIdWorld");
        String dashedUuid = "12345678-1234-1234-1234-1234567890ab";
        Path progFile = worldDir.resolve("betterquesting/QuestProgress.json");
        Files.createDirectories(progFile.getParent());
        Files.writeString(progFile, """
                {
                  "questProgress:9": {
                    "2:10": {
                      "integerID:3": 42,
                      "completed:9": {
                        "0:10": { "uuid:8": "%s", "timestamp:4": 1700000000 }
                      }
                    }
                  }
                }
                """.formatted(dashedUuid));

        String out = QuestAndPackInspector.inspectCompletedQuests(
                gameDir, worldDir, dashedUuid, "MinerJoe", "", "completed", 25);
        assertTrue(out.contains("MinerJoe [123456781234123412341234567890ab]"), "Got: " + out);
        assertTrue(out.contains("[Automation] Industrial Smelter (id: 42)"), "Got: " + out);
        assertFalse(out.contains("2:10"));
    }

    @Test
    void handlesNestedTaskItemBeforeIdSiblingQuestLineFilesAndUnpaddedStandardBase64() throws Exception {
        // 1. FTB Quests task where item: { id: ... } appears BEFORE the task's own top-level id
        Path ftbChapter = gameDir.resolve("config/ftbquests/quests/chapters/nested_task.snbt");
        Files.createDirectories(ftbChapter.getParent());
        Files.writeString(ftbChapter, """
                {
                  id: "CH_NEST"
                  title: "Nested Tasks"
                  quests: [
                    {
                      id: "Q_NEST"
                      title: "Craft a Hopper"
                      tasks: [
                        { item: { id: "minecraft:hopper", count: 1 }, id: "T_REAL_TASK" }
                      ]
                    }
                  ]
                }
                """);

        Path worldDir = gameDir.resolve("saves/EdgeCaseWorld");
        String playerUuid = "abcdef01-2345-6789-abcd-ef0123456789";
        Path ftbProg = worldDir.resolve("ftbquests/" + playerUuid + ".snbt");
        Files.createDirectories(ftbProg.getParent());
        Files.writeString(ftbProg, """
                {
                  uuid: "%s"
                  name: "TaskTester"
                  completed: {
                    "Q_NEST": 1700000000L
                    "T_REAL_TASK": true
                  }
                }
                """.formatted(playerUuid));

        String ftbOut = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, "TaskTester", "", "completed", 25);
        assertTrue(ftbOut.contains("Craft a Hopper"), "Got: " + ftbOut);
        assertFalse(ftbOut.contains("(id: T_REAL_TASK)"), "Real task ID after nested item.id should be filtered out: " + ftbOut);

        // 2. BQU split QuestLine.json (no embedded quests:9) + sibling entry file { idHigh:4, idLow:4 }
        //    + 22-char unpadded standard Base64 UUID containing '+' and '/'
        long high = 0xfbfffefdfcfbfaf9L; // yields '+' and '/' in standard Base64
        long low = 0xf8f7f6f5f4f3f2f1L;
        byte[] bytes = java.nio.ByteBuffer.allocate(16).putLong(high).putLong(low).array();
        String stdUnpaddedB64 = java.util.Base64.getEncoder().withoutPadding().encodeToString(bytes);
        assertTrue(stdUnpaddedB64.contains("+") || stdUnpaddedB64.contains("/"),
                "Precondition: expected standard Base64 chars (+ or /), got: " + stdUnpaddedB64);

        Path lineHeader = gameDir.resolve("config/betterquesting/DefaultQuests/QuestLines/Tier2/QuestLine.json");
        Files.createDirectories(lineHeader.getParent());
        Files.writeString(lineHeader, """
                {
                  "lineIDHigh:4": 55,
                  "lineIDLow:4": 66,
                  "properties:10": {
                    "betterquesting:10": { "name:8": "Tier 2 - MV" }
                  }
                }
                """);
        Path lineSibling = gameDir.resolve("config/betterquesting/DefaultQuests/QuestLines/Tier2/entry_0.json");
        Files.writeString(lineSibling, """
                {
                  "idHigh:4": %d,
                  "idLow:4": %d,
                  "x:3": 0,
                  "y:3": 0
                }
                """.formatted(high, low));

        Path splitQuest = gameDir.resolve("config/betterquesting/DefaultQuests/Quests/NoQuestLine/MvMachine.json");
        Files.createDirectories(splitQuest.getParent());
        Files.writeString(splitQuest, """
                {
                  "questIDHigh:4": %d,
                  "questIDLow:4": %d,
                  "properties:10": {
                    "betterquesting:10": { "name:8": "MV Assembler", "desc:8": "Assembles tier 2 parts." }
                  }
                }
                """.formatted(high, low));

        Path bqProg = worldDir.resolve("betterquesting/QuestProgress.json");
        Files.createDirectories(bqProg.getParent());
        Files.writeString(bqProg, """
                {
                  "questProgress:9": {
                    "2:10": {
                      "questID:8": "%s",
                      "completed:9": {
                        "0:10": { "uuid:8": "%s", "timestamp:4": 1700000000 }
                      }
                    }
                  }
                }
                """.formatted(stdUnpaddedB64, playerUuid));

        String bqOut = QuestAndPackInspector.inspectCompletedQuests(
                gameDir, worldDir, playerUuid, "MvPlayer", "", "completed", 25);
        assertTrue(bqOut.contains("MvPlayer [abcdef0123456789abcdef0123456789]"), "Got: " + bqOut);
        assertTrue(bqOut.contains("[Tier 2 - MV] MV Assembler"), "Expected sibling QuestLine chapter + quest resolved via unpadded standard Base64: " + bqOut);
        assertFalse(bqOut.contains("#2:10"));
    }
}
