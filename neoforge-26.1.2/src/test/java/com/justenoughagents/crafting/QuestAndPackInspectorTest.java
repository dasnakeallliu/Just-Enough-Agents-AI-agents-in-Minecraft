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
    void resolvesBetterQuestingNameCacheLiveHintAndNbtListKeyTwoColonTen() throws Exception {
        String playerUuidDashed = "8033af20-102c-40cf-a108-a624d2829d42";
        String playerUuidNoDash = "8033af20102c40cfa108a624d2829d42";

        Path bqDb = gameDir.resolve("config/betterquesting/QuestDatabase.json");
        Files.createDirectories(bqDb.getParent());
        Files.writeString(bqDb, """
                {
                  "questLines:9": {
                    "0:10": {
                      "lineID:3": 1,
                      "properties:10": { "betterquesting:10": { "name:8": "gtnh.line.lv.name" } },
                      "quests:9": {
                        "0:10": { "id:3": 10 }
                      }
                    }
                  },
                  "questDatabase:9": {
                    "2:10": {
                      "questID:3": 99,
                      "properties:10": { "betterquesting:10": { "name:8": "Wrong Quest At Index 2" } }
                    },
                    "5:10": {
                      "questID:3": 10,
                      "properties:10": { "betterquesting:10": { "name:8": "gtnh.quest.10.name", "desc:8": "gtnh.quest.10.desc" } },
                      "tasks:9": { "0:10": { "id:8": "gregtech:gt.blockmachines" } }
                    }
                  }
                }
                """);

        Path langFile = gameDir.resolve("config/betterquesting/resources/gtnh/lang/en_US.lang");
        Files.createDirectories(langFile.getParent());
        Files.writeString(langFile, """
                # Better Questing localization
                gtnh.line.lv.name=§6Tier 1 - LV
                gtnh.quest.10.name=Basic Steam Turbine
                gtnh.quest.10.desc=Generate your first EU.
                """);

        Path worldDir = gameDir.resolve("saves/GtWorld");
        Path nameCache = worldDir.resolve("betterquesting/NameCache.json");
        Files.createDirectories(nameCache.getParent());
        Files.writeString(nameCache, """
                {
                  "nameCache:9": {
                    "0:10": {
                      "isOP:1": 1,
                      "uuid:8": "8033af20-102c-40cf-a108-a624d2829d42",
                      "name:8": "AlexMiner"
                    }
                  }
                }
                """);

        Path bqProg = worldDir.resolve("betterquesting/QuestProgress.json");
        Files.writeString(bqProg, """
                {
                  "questProgress:9": {
                    "2:10": {
                      "questID:3": 10,
                      "completed:9": {
                        "0:10": { "uuid:8": "8033af20102c40cfa108a624d2829d42", "timestamp:4": 1700000000 }
                      }
                    },
                    "7:10": {
                      "completed:9": {
                        "0:10": { "uuid:8": "8033af20102c40cfa108a624d2829d42", "timestamp:4": 1700000001 }
                      }
                    }
                  }
                }
                """);

        // NameCache.json resolves raw UUID -> AlexMiner, "2:10" resolves via questID:3=10, missing questID "7:10" is never mislabeled
        String fromCache = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, playerUuidNoDash, "", "completed", 25);
        assertTrue(fromCache.contains("AlexMiner [" + playerUuidNoDash + "]"), fromCache);
        assertTrue(fromCache.contains("[Tier 1 - LV] Basic Steam Turbine (id: 10)"), fromCache);
        assertFalse(fromCache.contains("Wrong Quest At Index 2"), fromCache);
        assertFalse(fromCache.contains("Quest #2:10"), fromCache);
        assertFalse(fromCache.contains("Chapter 2"), fromCache);
        assertTrue(fromCache.contains("Unresolved quest entry (NBT list key 7:10"), fromCache);

        // Live player name hint takes precedence over NameCache / works when cache is absent
        Path noCacheWorld = gameDir.resolve("saves/NoCacheWorld");
        Files.createDirectories(noCacheWorld.resolve("betterquesting"));
        Files.copy(bqProg, noCacheWorld.resolve("betterquesting/QuestProgress.json"));
        String fromHint = QuestAndPackInspector.inspectCompletedQuests(
                gameDir, noCacheWorld, playerUuidDashed, "", "completed", 25, "LivePlayer");
        assertTrue(fromHint.contains("LivePlayer [" + playerUuidNoDash + "]"), fromHint);
        assertTrue(fromHint.contains("[Tier 1 - LV] Basic Steam Turbine (id: 10)"), fromHint);

        // Raw "2:10" without any questID must NEVER match questDatabase["2:10"] or be called Chapter 2 Quest 10
        Path rawKeyWorld = gameDir.resolve("saves/RawKeyWorld");
        Files.createDirectories(rawKeyWorld.resolve("betterquesting"));
        Files.writeString(rawKeyWorld.resolve("betterquesting/QuestProgress.json"), """
                {
                  "questProgress:9": {
                    "2:10": {
                      "completed:9": {
                        "0:10": { "uuid:8": "8033af20102c40cfa108a624d2829d42", "timestamp:4": 1700000000 }
                      }
                    }
                  }
                }
                """);
        String rawOut = QuestAndPackInspector.inspectCompletedQuests(
                gameDir, rawKeyWorld, playerUuidNoDash, "", "completed", 25, "LivePlayer");
        assertFalse(rawOut.contains("Wrong Quest At Index 2"), rawOut);
        assertFalse(rawOut.contains("Quest #2:10"), rawOut);
        assertFalse(rawOut.contains("Chapter 2"), rawOut);
        assertTrue(rawOut.contains("Unresolved quest entry (NBT list key 2:10"), rawOut);
    }

    @Test
    void resolvesBquSplitQuestsHighLowLongIdsAndBase64Uuid() throws Exception {
        long high = 0x123456789ABCDEF0L;
        long low = 0x0FEDCBA987654321L;
        java.util.UUID questUuid = new java.util.UUID(high, low);
        byte[] uuidBytes = java.nio.ByteBuffer.allocate(16).putLong(high).putLong(low).array();
        String b64 = java.util.Base64.getUrlEncoder().encodeToString(uuidBytes);

        Path lineFile = gameDir.resolve("config/betterquesting/DefaultQuests/QuestLines/Steam_Age/QuestLine.json");
        Files.createDirectories(lineFile.getParent());
        Files.writeString(lineFile, """
                {
                  "lineIDHigh:4": 1,
                  "lineIDLow:4": 2,
                  "properties:10": { "betterquesting:10": { "name:8": "Steam Age" } }
                }
                """);
        Path lineEntry = gameDir.resolve("config/betterquesting/DefaultQuests/QuestLines/Steam_Age/" + b64 + ".json");
        Files.writeString(lineEntry, "{\n  \"idHigh:4\": " + high + ",\n  \"idLow:4\": " + low + "\n}\n");

        Path questFile = gameDir.resolve("config/betterquesting/DefaultQuests/Quests/NoQuestLine/Bronze_Boiler-" + b64 + ".json");
        Files.createDirectories(questFile.getParent());
        Files.writeString(questFile, """
                {
                  "questIDHigh:4": 1311768467463790320,
                  "questIDLow:4": 1147797409030816545,
                  "integerID:3": 42,
                  "properties:10": { "betterquesting:10": { "name:8": "Bronze Boiler", "desc:8": "Boil water into steam." } },
                  "tasks:9": { "0:10": { "id:8": "gregtech:gt.blockmachines" } }
                }
                """);

        // Split quest progress using questID:8 base64 and questIDHigh:4 + questIDLow:4
        Path worldDir = gameDir.resolve("saves/BquWorld");
        Path splitProg = worldDir.resolve("betterquesting/QuestProgress/Steam_Age/" + b64 + ".json");
        Files.createDirectories(splitProg.getParent());
        Files.writeString(splitProg, "{\n"
                + "  \"questIDHigh:4\": " + high + ",\n"
                + "  \"questIDLow:4\": " + low + ",\n"
                + "  \"completed:9\": { \"0:10\": { \"uuid:8\": \"8033af20-102c-40cf-a108-a624d2829d42\", \"timestamp:4\": 1700000000 } }\n"
                + "}\n");

        String out = QuestAndPackInspector.inspectCompletedQuests(
                gameDir, worldDir, "8033af20-102c-40cf-a108-a624d2829d42", "", "completed", 25, "Builder");
        assertTrue(out.contains("Builder [8033af20102c40cfa108a624d2829d42]"), out);
        assertTrue(out.contains("[Steam Age] Bronze Boiler (id: " + questUuid + ")"), out);

        // Hyphen inside Base64URL suffix must still decode cleanly (0xf8 -> Base64URL starts with "-A...")
        long hDash = 0xf83456789ABCDEF0L;
        long lDash = 0x0FEDCBA987654321L;
        java.util.UUID dashUuid = new java.util.UUID(hDash, lDash);
        byte[] dashBytes = java.nio.ByteBuffer.allocate(16).putLong(hDash).putLong(lDash).array();
        String b64Dash = java.util.Base64.getUrlEncoder().encodeToString(dashBytes);
        assertTrue(b64Dash.contains("-"), "Expected '-' in Base64URL UUID: " + b64Dash);
        Path dashQuest = gameDir.resolve("config/betterquesting/DefaultQuests/Quests/HV_Age-" + b64Dash + "/My_Dash_Quest-" + b64Dash + ".json");
        Files.createDirectories(dashQuest.getParent());
        Files.writeString(dashQuest, """
                {
                  "properties:10": { "betterquesting:10": { "name:8": "Hyphen B64 Quest" } }
                }
                """);
        Path dashProg = worldDir.resolve("betterquesting/QuestProgress/HV_Age/" + b64Dash + ".json");
        Files.createDirectories(dashProg.getParent());
        Files.writeString(dashProg, "{\n"
                + "  \"questID:8\": \"" + b64Dash + "\",\n"
                + "  \"completed:9\": { \"0:10\": { \"uuid:8\": \"8033af20-102c-40cf-a108-a624d2829d42\", \"timestamp:4\": 1700000002 } }\n"
                + "}\n");
        String dashOut = QuestAndPackInspector.inspectCompletedQuests(
                gameDir, worldDir, "8033af20-102c-40cf-a108-a624d2829d42", "", "completed", 25, "Builder");
        assertTrue(dashOut.contains("[HV Age] Hyphen B64 Quest (id: " + dashUuid + ")"), dashOut);
    }

    @Test
    void resolvesModernFtbQuestsLangEnUsSnbtAndTaskItemObjects() throws Exception {
        Path chapter = gameDir.resolve("config/ftbquests/quests/chapters/industrial.snbt");
        Files.createDirectories(chapter.getParent());
        Files.writeString(chapter, """
                {
                  id: "00000000000000AA"
                  quests: [
                    {
                      tasks: [
                        {
                          item: { count: 1, id: "mekanism:metallurgic_infuser" }
                          id: "TASK_HEX_01"
                          type: "item"
                        }
                      ]
                      rewards: [
                        {
                          id: "REWARD_HEX_01"
                          title: "Not The Quest Title"
                          item: { count: 4, id: "minecraft:iron_ingot" }
                        }
                      ]
                      id: "0123456789ABCDEF"
                      x: 0.0d
                      y: 0.0d
                    },
                    {
                      tasks: [
                        {
                          item: { count: 1, id: "mekanism:steel_casing" }
                          id: "TASK_HEX_02"
                          type: "item"
                        }
                      ]
                      id: "0123456789ABCDE0"
                      x: 2.0d
                      y: 0.0d
                    }
                  ]
                }
                """);

        Path lang = gameDir.resolve("config/ftbquests/quests/lang/en_us.snbt");
        Files.createDirectories(lang.getParent());
        Files.writeString(lang, """
                {
                  chapter.00000000000000AA.title: "&bIndustrial Era"
                  quest.0123456789ABCDEF.title: "Build the Infuser"
                  quest.0123456789ABCDEF.quest_subtitle: "Entry to Mekanism"
                  quest.0123456789ABCDEF.quest_desc: [
                    "Craft your first &eMetallurgic Infuser&r."
                    "Power it with FE."
                  ]
                  task.TASK_HEX_02.title: "Craft Steel Casing"
                }
                """);

        String search = QuestAndPackInspector.inspectQuests(gameDir, "metallurgic_infuser", 10);
        assertTrue(search.contains("[FTB Quests | Industrial Era] Build the Infuser"), search);
        assertTrue(search.contains("Entry to Mekanism"), search);
        assertTrue(search.contains("Craft your first Metallurgic Infuser."), search);
        assertFalse(search.contains("Not The Quest Title"), search);

        // Verify task ID came from top-level field (not nested item.id) via task.<id>.title fallback
        String taskFallback = QuestAndPackInspector.inspectQuests(gameDir, "steel_casing", 10);
        assertTrue(taskFallback.contains("[FTB Quests | Industrial Era] Craft Steel Casing"), taskFallback);

        // World progress with FTB Teams player_name / ftbteams:display_name
        Path worldDir = gameDir.resolve("saves/ModernWorld");
        String playerUuid = "8033af20-102c-40cf-a108-a624d2829d42";
        Path playerTeam = worldDir.resolve("ftbteams/player/" + playerUuid + ".snbt");
        Files.createDirectories(playerTeam.getParent());
        Files.writeString(playerTeam, """
                {
                  id: "8033af20-102c-40cf-a108-a624d2829d42"
                  type: "player"
                  player_name: "CraftyDev"
                  properties: {
                    "ftbteams:display_name": "CraftyDev"
                  }
                }
                """);
        Path progress = worldDir.resolve("ftbquests/" + playerUuid + ".snbt");
        Files.createDirectories(progress.getParent());
        Files.writeString(progress, """
                {
                  uuid: "8033af20-102c-40cf-a108-a624d2829d42"
                  task_progress: {
                    "TASK_HEX_02": 1L
                  }
                  completed: {
                    "0123456789ABCDEF": 1700000000L
                    "TASK_HEX_01": true
                  }
                }
                """);

        String progOut = QuestAndPackInspector.inspectCompletedQuests(gameDir, worldDir, playerUuid, "", "all", 25);
        assertTrue(progOut.contains("CraftyDev [" + playerUuid + "]"), progOut);
        assertTrue(progOut.contains("[Industrial Era] Build the Infuser (id: 0123456789ABCDEF)"), progOut);
        assertFalse(progOut.contains("TASK_HEX_01"), progOut);
        assertTrue(progOut.contains("[Industrial Era] Craft Steel Casing (id: 0123456789ABCDE0)"), progOut);
    }

    @Test
    void loadsBetterQuestingDefinitionsFromActiveWorldDirectory() throws Exception {
        // No config/betterquesting/ directory at all — definitions live only inside <worldDir>/betterquesting/
        Path worldDir = gameDir.resolve("saves/WorldOnlyBq");
        Path bqDir = worldDir.resolve("betterquesting");
        Files.createDirectories(bqDir);
        Files.writeString(bqDir.resolve("QuestDatabase.json"), """
                {
                  "questDatabase:9": {
                    "2:10": {
                      "questID:3": 10,
                      "properties:10": {
                        "betterquesting:10": {
                          "name:8": "World DB Quest",
                          "desc:8": "Loaded straight from the active world save."
                        }
                      }
                    }
                  }
                }
                """);
        Files.writeString(bqDir.resolve("QuestLines.json"), """
                {
                  "questLines:9": {
                    "0:10": {
                      "lineID:3": 1,
                      "properties:10": { "betterquesting:10": { "name:8": "World Chapter" } },
                      "quests:9": { "0:10": { "id:3": 10 } }
                    }
                  }
                }
                """);
        Files.writeString(bqDir.resolve("NameCache.json"), """
                {
                  "nameCache:9": {
                    "0:10": {
                      "uuid:8": "8033af20-102c-40cf-a108-a624d2829d42",
                      "name:8": "WorldPlayer"
                    }
                  }
                }
                """);
        Files.writeString(bqDir.resolve("QuestProgress.json"), """
                {
                  "questProgress:9": {
                    "2:10": {
                      "questID:3": 10,
                      "completed:9": {
                        "0:10": { "uuid:8": "8033af20102c40cfa108a624d2829d42", "timestamp:4": 1700000000 }
                      }
                    }
                  }
                }
                """);

        String out = QuestAndPackInspector.inspectCompletedQuests(
                gameDir, worldDir, "8033af20102c40cfa108a624d2829d42", "", "completed", 25);
        assertTrue(out.contains("WorldPlayer [8033af20102c40cfa108a624d2829d42]"), out);
        assertTrue(out.contains("[World Chapter] World DB Quest (id: 10)"), out);
        assertTrue(out.contains("Completed: 1 / 1 (100.0%)"), out);
    }
}
