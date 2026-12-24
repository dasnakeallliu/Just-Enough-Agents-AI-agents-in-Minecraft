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
    void resolvesFtbQuests2100LangEnUsSnbtAndFtbTeamsPlayerName() throws Exception {
        Path langFile = gameDir.resolve("config/ftbquests/quests/lang/en_us.snbt");
        Files.createDirectories(langFile.getParent());
        Files.writeString(langFile, """
                {
                  // FTB Quests 2100+ externalized lang entries
                  "chapter.0001ABCD0001ABCD.title": "&aAge of Steam"
                  "quest.44A5523F7A909209.title": "Punch a Tree"
                  "quest.44A5523F7A909209.quest_subtitle": "Getting started"
                  "quest.44A5523F7A909209.quest_desc": [
                    "No tools, no house, no plan."
                    "Click [Next] to gather \\"oak\\" logs."
                  ]
                  "quest.9999000011112222.title": "Smelt Iron"
                }
                """);

        Path chFile = gameDir.resolve("config/ftbquests/quests/chapters/getting_started.snbt");
        Files.createDirectories(chFile.getParent());
        Files.writeString(chFile, """
                {
                  id: "0001ABCD0001ABCD"
                  title: "{chapter.0001ABCD0001ABCD.title}"
                  filename: "getting_started"
                  quests: [
                    {
                      id: "44A5523F7A909209"
                      tasks: [{
                        id: "1111222233334444"
                        item: { count: 1, id: "minecraft:oak_log" }
                        title: "Task Only Title"
                        type: "item"
                      }]
                    },
                    {
                      id: "9999000011112222"
                      tasks: [{
                        id: "5555666677778888"
                        item: { count: 1, id: "minecraft:iron_ingot" }
                        type: "item"
                      }]
                    }
                  ]
                }
                """);

        String overview = QuestAndPackInspector.inspectQuests(gameDir, "", 10);
        assertTrue(overview.contains("Age of Steam"), "Should resolve chapter title from lang/en_us.snbt: " + overview);

        String hit = QuestAndPackInspector.inspectQuests(gameDir, "oak_log", 10);
        assertTrue(hit.contains("Age of Steam"), "Should show resolved chapter title: " + hit);
        assertTrue(hit.contains("Punch a Tree"), "Should resolve quest title from lang/en_us.snbt: " + hit);
        assertFalse(hit.contains("Task Only Title"), "Must not grab nested task title as quest title: " + hit);
        assertTrue(hit.contains("Getting started"), "Should resolve quest_subtitle: " + hit);
        assertTrue(hit.contains("Click [Next] to gather \"oak\" logs."), "Should handle brackets and escaped quotes in quest_desc: " + hit);

        // Progress with FTB Teams player file (no usercache.json / NameCache.json)
        Path worldDir = gameDir.resolve("saves/LangWorld");
        String playerUuid = "8033af20-102c-40cf-a108-a624d2829d42";
        Path teamFile = worldDir.resolve("ftbteams/player/" + playerUuid + ".snbt");
        Files.createDirectories(teamFile.getParent());
        Files.writeString(teamFile, """
                {
                  id: "8033af20-102c-40cf-a108-a624d2829d42"
                  type: "player"
                  player_name: "Alex"
                  properties: {
                    "ftbteams:display_name": "Alex"
                  }
                }
                """);
        Path ftbProg = worldDir.resolve("ftbquests/" + playerUuid + ".snbt");
        Files.createDirectories(ftbProg.getParent());
        Files.writeString(ftbProg, """
                {
                  uuid: "8033af20-102c-40cf-a108-a624d2829d42"
                  completed: {
                    "44A5523F7A909209": 1700000000L
                    "1111222233334444": true
                  }
                  task_progress: {
                    "5555666677778888": 1L
                  }
                }
                """);

        String progress = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, playerUuid, "", "all", 25);
        assertTrue(progress.contains("Alex ["), "Should display player username from FTB Teams instead of bare UUID: " + progress);
        assertTrue(progress.contains("[Age of Steam] Punch a Tree"), "Should enrich completed quest from lang/en_us.snbt: " + progress);
        assertTrue(progress.contains("[Age of Steam] Smelt Iron"), "Should map task_progress to quest title from lang/en_us.snbt: " + progress);
        assertFalse(progress.contains("1111222233334444"), "Task ID must not duplicate completed quest: " + progress);
        assertTrue(progress.contains("Completed: 1 / 2"), "Should report accurate completion count: " + progress);
    }

    @Test
    void resolvesBetterQuestingNameCacheQuestIdHighLowSplitQuestsAndLang() throws Exception {
        java.util.UUID q1Uuid = java.util.UUID.fromString("112210f4-7de9-8115-f24b-45c7344f1288");
        long q1High = q1Uuid.getMostSignificantBits();
        long q1Low = q1Uuid.getLeastSignificantBits();

        java.util.UUID q2Uuid = java.util.UUID.fromString("22334455-6677-8899-aabb-ccddeeff0011");
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(16);
        buf.putLong(q2Uuid.getMostSignificantBits());
        buf.putLong(q2Uuid.getLeastSignificantBits());
        String q2B64UrlNoPad = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(buf.array());

        // Localization file with %n and color codes + BQU betterquesting.quest.<b64>.name key
        Path langFile = gameDir.resolve("config/betterquesting/resources/pack/lang/en_us.lang");
        Files.createDirectories(langFile.getParent());
        Files.writeString(langFile,
                "pack.line.steam.name=§6Steam Age\n"
                        + "pack.quest.boiler.name=§aBronze Boiler\n"
                        + "pack.quest.boiler.desc=Craft a small boiler%nfor steam power.\n"
                        + "betterquesting.quest." + q2B64UrlNoPad + ".name=Bauxite Electrolysis\n"
        );

        // Split QuestLine JSON (must NOT be mis-parsed as a quest)
        Path lineFile = gameDir.resolve("config/betterquesting/DefaultQuests/QuestLines/Steam_Age-AAAAAAAAAAAAAAAAAAAABQ==/QuestLine.json");
        Files.createDirectories(lineFile.getParent());
        Files.writeString(lineFile, """
                {
                  "properties:10": {
                    "betterquesting:10": {
                      "name:8": "pack.line.steam.name"
                    }
                  },
                  "quests:9": {
                    "0:10": {
                      "questIDHigh:4": %d,
                      "questIDLow:4": %d
                    },
                    "1:10": {
                      "questID:8": "%s"
                    }
                  }
                }
                """.formatted(q1High, q1Low, q2B64UrlNoPad));

        // Split Quest JSON with questIDHigh:4 + questIDLow:4
        Path q1File = gameDir.resolve("config/betterquesting/DefaultQuests/Quests/Steam_Age-AAAAAAAAAAAAAAAAAAAABQ==/Boiler.json");
        Files.createDirectories(q1File.getParent());
        Files.writeString(q1File, """
                {
                  "questIDHigh:4": %d,
                  "questIDLow:4": %d,
                  "properties:10": {
                    "betterquesting:10": {
                      "name:8": "pack.quest.boiler.name",
                      "desc:8": "pack.quest.boiler.desc"
                    }
                  },
                  "tasks:9": {
                    "0:10": { "id:8": "gregtech:gt.blockmachines" }
                  }
                }
                """.formatted(q1High, q1Low));

        // Split Quest JSON with questID:8 Base64URL and title resolved from betterquesting.quest.<b64>.name
        Path q2File = gameDir.resolve("config/betterquesting/DefaultQuests/Quests/Steam_Age-AAAAAAAAAAAAAAAAAAAABQ==/Electrolysis.json");
        Files.writeString(q2File, """
                {
                  "questID:8": "%s",
                  "properties:10": {
                    "betterquesting:10": {
                      "name:8": "",
                      "desc:8": "Process bauxite."
                    }
                  },
                  "tasks:9": {
                    "0:10": { "id:8": "gregtech:gt.metaitem.01" }
                  }
                }
                """.formatted(q2B64UrlNoPad));

        String questOverview = QuestAndPackInspector.inspectQuests(gameDir, "", 10);
        assertTrue(questOverview.contains("Steam Age (2 quests)"), "QuestLine must not be counted as a quest: " + questOverview);

        String boilerSearch = QuestAndPackInspector.inspectQuests(gameDir, "boiler", 10);
        assertTrue(boilerSearch.contains("[Better Questing | Steam Age] Bronze Boiler"), "Should resolve .lang title and QuestLine chapter: " + boilerSearch);
        assertTrue(boilerSearch.contains("for steam power."), "Should expand %n in .lang desc: " + boilerSearch);

        // World progress using NBT list entry key "2:10" with questIDHigh:4/questIDLow:4 + NameCache.json
        Path worldDir = gameDir.resolve("saves/GtnhStyle");
        String playerCompact = "8033af20102c40cfa108a624d2829d42";
        String playerDashed = "8033af20-102c-40cf-a108-a624d2829d42";

        Path nameCache = worldDir.resolve("betterquesting/NameCache.json");
        Files.createDirectories(nameCache.getParent());
        Files.writeString(nameCache, """
                {
                  "nameCache:9": {
                    "0:10": {
                      "uuid:8": "%s",
                      "name:8": "BuilderSteve",
                      "isOP:1": 0
                    }
                  }
                }
                """.formatted(playerDashed));

        Path qp = worldDir.resolve("betterquesting/QuestProgress.json");
        Files.writeString(qp, """
                {
                  "questProgress:9": {
                    "2:10": {
                      "questIDHigh:4": %d,
                      "questIDLow:4": %d,
                      "completed:9": {
                        "0:10": { "uuid:8": "%s", "timestamp:4": 1700000000 }
                      }
                    },
                    "5:10": {
                      "questID:8": "%s",
                      "tasks:9": {
                        "0:10": {
                          "completeUsers:9": [ "%s" ]
                        }
                      }
                    }
                  }
                }
                """.formatted(q1High, q1Low, playerDashed, q2B64UrlNoPad, playerDashed));

        String out = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, playerCompact, "", "all", 25);
        assertTrue(out.contains("BuilderSteve [" + playerCompact + "]"), "Should resolve player name from NameCache.json: " + out);
        assertTrue(out.contains("[Steam Age] Bronze Boiler"), "Should resolve '2:10' entry via questIDHigh/Low: " + out);
        assertTrue(out.contains("[Steam Age] Bauxite Electrolysis"), "Should resolve base64 questID:8 and lang key: " + out);
        assertFalse(out.contains("2:10"), "Must never leak raw NBT list entry key '2:10' when questIDHigh/Low resolves: " + out);
        assertFalse(out.contains("Chapter 2"), "Must never mislabel '2:10' as Chapter 2: " + out);
        assertTrue(out.contains("Completed: 1 / 2"), "Should report 1/2 completed: " + out);
    }

    @Test
    void usesLivePlayerNameHintAndNeverMislabelsUnresolvedTwoColonTen() throws Exception {
        Path worldDir = gameDir.resolve("saves/LiveHintWorld");
        String playerCompact = "8033af20102c40cfa108a624d2829d42";
        String playerDashed = "8033af20-102c-40cf-a108-a624d2829d42";

        Path qp = worldDir.resolve("betterquesting/QuestProgress.json");
        Files.createDirectories(qp.getParent());
        // No questID / questIDHigh / questIDLow / integerID at all — only NBT list key "2:10"
        Files.writeString(qp, """
                {
                  "questProgress:9": {
                    "2:10": {
                      "completed:9": {
                        "0:10": { "uuid:8": "%s", "timestamp:4": 1700000000 }
                      }
                    }
                  }
                }
                """.formatted(playerDashed));

        // No NameCache.json and no usercache.json — rely purely on livePlayerNameHint
        String out = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, playerCompact, "GregPlayer", "", "completed", 25);
        assertTrue(out.contains("GregPlayer [" + playerCompact + "]"), "Should display live player name hint prominently: " + out);
        assertTrue(out.contains("Unresolved entry (missing questID"), "Should explain unresolved NBT list key clearly: " + out);
        assertFalse(out.contains("Quest #2:10"), "Must not label as Quest #2:10: " + out);
        assertFalse(out.contains("Chapter 2"), "Must not label as Chapter 2: " + out);
        assertFalse(out.contains("(id: 2:10)"), "Must not emit misleading (id: 2:10): " + out);
        assertFalse(out.contains("Progress: " + playerCompact), "Must never display bare UUID when live player name is given: " + out);

        // Path traversal inside livePlayerNameHint must be ignored safely
        String badHint = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, playerCompact, "../evil", "", "completed", 25);
        assertFalse(badHint.contains("../evil"));
    }

    @Test
    void resolvesQuestDatabaseAndIntegerIdAndSplitProgress() throws Exception {
        Path dbFile = gameDir.resolve("config/betterquesting/QuestDatabase.json");
        Files.createDirectories(dbFile.getParent());
        Files.writeString(dbFile, """
                {
                  "questLines:9": {
                    "0:10": {
                      "properties:10": { "betterquesting:10": { "name:8": "Tier 0" } },
                      "quests:9": {
                        "0:10": { "id:3": 42 },
                        "1:10": { "id:3": 99 }
                      }
                    }
                  },
                  "questDatabase:9": {
                    "0:10": {
                      "questID:3": 42,
                      "properties:10": { "betterquesting:10": { "name:8": "Wood Tools", "desc:8": "Craft wooden tools." } }
                    },
                    "1:10": {
                      "integerID:3": 99,
                      "properties:10": { "betterquesting:10": { "name:8": "Stone Age", "desc:8": "Mine cobble." } }
                    }
                  }
                }
                """);

        Path worldDir = gameDir.resolve("saves/DbWorld");
        String playerDashed = "11111111-2222-3333-4444-555555555555";
        Path splitQp = worldDir.resolve("betterquesting/QuestProgress/42.json");
        Files.createDirectories(splitQp.getParent());
        Files.writeString(splitQp, """
                {
                  "questID:3": 42,
                  "completed:9": {
                    "0:10": { "uuid:8": "%s", "timestamp:4": 1700000000 }
                  }
                }
                """.formatted(playerDashed));
        Path splitQp2 = worldDir.resolve("betterquesting/QuestProgress/99.json");
        Files.writeString(splitQp2, """
                {
                  "integerID:3": 99,
                  "tasks:9": {
                    "0:10": {
                      "userProgress:9": {
                        "%s": { "value:3": 1 }
                      }
                    }
                  }
                }
                """.formatted(playerDashed));

        String out = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, playerDashed, "Miner", "", "all", 25);
        assertTrue(out.contains("Miner ["), "Should show live name hint: " + out);
        assertTrue(out.contains("[Tier 0] Wood Tools"), "Should resolve QuestDatabase questID:3 + QuestLine: " + out);
        assertTrue(out.contains("[Tier 0] Stone Age"), "Should resolve integerID:3 + userProgress keyed by UUID: " + out);
        assertTrue(out.contains("Completed: 1 / 2"), "Should count 1/2 completed: " + out);
    }

    @Test
    void handlesWorldDirBqSplitQuestLineSiblingsJsonArrayTasksAndHyphenatedBase64Url() throws Exception {
        // Construct a UUID whose Base64URL encoding contains '-' (bytes 0xFB -> '-')
        java.util.UUID hyphenUuid = java.util.UUID.fromString("fbfbfbfb-fbfb-4fbf-bfbf-fbfbfbfbfbfb");
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.allocate(16);
        bb.putLong(hyphenUuid.getMostSignificantBits());
        bb.putLong(hyphenUuid.getLeastSignificantBits());
        String b64UrlHyphen = java.util.Base64.getUrlEncoder().encodeToString(bb.array());
        assertTrue(b64UrlHyphen.contains("-"), "Test UUID Base64URL should contain '-': " + b64UrlHyphen);

        Path worldDir = gameDir.resolve("saves/WorldBqOnly");
        // Put QuestLine.json + sibling entry file (no embedded quests:9 list) and Quest JSON ONLY under worldDir/betterquesting/
        Path lineJson = worldDir.resolve("betterquesting/DefaultQuests/QuestLines/HV_Age/QuestLine.json");
        Files.createDirectories(lineJson.getParent());
        Files.writeString(lineJson, """
                {
                  "lineIDHigh:4": 100,
                  "lineIDLow:4": 200,
                  "properties:10": {
                    "betterquesting:10": { "name:8": "High Voltage" }
                  }
                }
                """);
        Path siblingEntry = worldDir.resolve("betterquesting/DefaultQuests/QuestLines/HV_Age/000_Sibling.json");
        Files.writeString(siblingEntry, """
                {
                  "idHigh:4": %d,
                  "idLow:4": %d
                }
                """.formatted(hyphenUuid.getMostSignificantBits(), hyphenUuid.getLeastSignificantBits()));

        // Split quest file whose filename contains the hyphenated Base64URL suffix and JsonArray tasks/rewards
        Path splitQuest = worldDir.resolve("betterquesting/DefaultQuests/Quests/Misc/Cleanroom-" + b64UrlHyphen + ".json");
        Files.createDirectories(splitQuest.getParent());
        Files.writeString(splitQuest, """
                {
                  "properties:10": {
                    "betterquesting:10": {
                      "name:8": "Cleanroom Controller",
                      "desc:8": "Build the HV cleanroom."
                    }
                  },
                  "tasks:9": [
                    { "id:8": "gregtech:gt.cleanroom" }
                  ],
                  "rewards:9": [
                    { "id:8": "minecraft:emerald" }
                  ]
                }
                """);

        // World QuestProgress.json with tasks:9 as JsonArray
        String playerUuid = "8033af20-102c-40cf-a108-a624d2829d42";
        Path qp = worldDir.resolve("betterquesting/QuestProgress.json");
        Files.writeString(qp, """
                {
                  "questProgress:9": {
                    "2:10": {
                      "questIDHigh:4": %d,
                      "questIDLow:4": %d,
                      "tasks:9": [
                        { "completeUsers:9": [ "%s" ] }
                      ]
                    }
                  }
                }
                """.formatted(hyphenUuid.getMostSignificantBits(), hyphenUuid.getLeastSignificantBits(), playerUuid));

        String out = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, playerUuid, "HVPlayer", "", "all", 25);
        assertTrue(out.contains("HVPlayer ["), "Should display live player name hint: " + out);
        assertTrue(out.contains("[High Voltage] Cleanroom Controller"), "Should resolve sibling QuestLine + world-dir DefaultQuests + hyphenated Base64URL suffix + JsonArray tasks: " + out);
        assertTrue(out.contains("gregtech:gt.cleanroom"), "Should extract items from JsonArray tasks: " + out);
        assertFalse(out.contains("2:10"), "Must not leak raw NBT list entry key: " + out);
    }

    @Test
    void doesNotHijackFtbTaskIdFromNestedItemIdWhenTaskHasNoId() throws Exception {
        Path langFile = gameDir.resolve("config/ftbquests/quests/lang/en_us.snbt");
        Files.createDirectories(langFile.getParent());
        Files.writeString(langFile, """
                {
                  "chapter.1111000011110000.title": "Nested Safety"
                  "quest.AAAA0000BBBB0000.title": "Craft Iron Block"
                }
                """);
        Path chFile = gameDir.resolve("config/ftbquests/quests/chapters/nested.snbt");
        Files.createDirectories(chFile.getParent());
        Files.writeString(chFile, """
                {
                  id: "1111000011110000"
                  quests: [
                    {
                      id: "AAAA0000BBBB0000"
                      tasks: [{
                        item: { count: 1, id: "minecraft:iron_block" }
                        type: "item"
                      }]
                    }
                  ]
                }
                """);
        Path worldDir = gameDir.resolve("saves/NestedTaskWorld");
        String playerUuid = "8033af20-102c-40cf-a108-a624d2829d42";
        Path ftbProg = worldDir.resolve("ftbquests/" + playerUuid + ".snbt");
        Files.createDirectories(ftbProg.getParent());
        Files.writeString(ftbProg, """
                {
                  uuid: "8033af20-102c-40cf-a108-a624d2829d42"
                  name: "SafetyTester"
                  completed: {
                    "minecraft:iron_block": true
                  }
                }
                """);

        // If item.id had been falsely registered as a taskId, "minecraft:iron_block" would have been filtered out
        String out = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, playerUuid, "", "completed", 25);
        assertTrue(out.contains("SafetyTester ["), "Should show FTB Quests player name: " + out);
        assertTrue(out.contains("minecraft:iron_block"), "Must not register nested item.id as a task ID: " + out);
    }
}
