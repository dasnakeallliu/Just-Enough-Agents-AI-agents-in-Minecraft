package com.justenoughagents.network;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.justenoughagents.agent.AgentOrchestrator;
import com.justenoughagents.agent.AgentTool;
import com.justenoughagents.agent.JeaToolRegistry;
import com.justenoughagents.llm.LlmModels;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ClientSessionStateTest {

    @Test
    void clearActiveSessionContentClearsOnlyActiveAndPersistsEmptyContextFile(@TempDir Path tempDir) throws Exception {
        ClientSessionState state = ClientSessionState.createForTesting(tempDir);

        String chat1Id = state.getActiveSessionId();
        state.appendMessageToActiveSession(LlmModels.ChatMessage.user("How do I automate pistons?"));
        state.appendMessageToActiveSession(LlmModels.ChatMessage.assistant("Use a Crafter with iron, cobble, planks, redstone."));

        ClientSessionState.ChatSession chat2 = state.createNewSession();
        String chat2Id = chat2.id;
        chat2.title = "AE2 Autocrafting";
        chat2.lastPromptTokens = 12345;
        chat2.lastPromptMessageCount = 2;
        state.appendMessageToActiveSession(LlmModels.ChatMessage.user("Set up ME Pattern Provider"));
        state.appendMessageToActiveSession(LlmModels.ChatMessage.assistant("Place a Pattern Provider next to your assembler."));

        assertEquals(chat2Id, state.getActiveSessionId());
        assertEquals(2, state.getChatHistory().size());

        // Clear active session content
        state.clearActiveSessionContent();

        // Session stays alive with same ID, messages cleared, reported tokens reset
        assertEquals(chat2Id, state.getActiveSessionId());
        assertTrue(state.getChatHistory().isEmpty());
        assertEquals(-1, chat2.lastPromptTokens);
        assertEquals(-1, chat2.lastPromptMessageCount);
        assertEquals(2, state.getSessions().size());

        // Dedicated file on disk for active session is updated with empty messages
        Path chat2File = state.resolveChatContextFile(chat2Id);
        assertTrue(Files.isRegularFile(chat2File));
        JsonObject chat2Json = JsonParser.parseString(Files.readString(chat2File, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(chat2Id, chat2Json.get("id").getAsString());
        assertEquals(0, chat2Json.getAsJsonArray("messages").size());

        // Other chat (chat1) is untouched both in memory and on disk
        state.selectSession(chat1Id);
        assertEquals(2, state.getChatHistory().size());
        Path chat1File = state.resolveChatContextFile(chat1Id);
        assertTrue(Files.isRegularFile(chat1File));
        JsonObject chat1Json = JsonParser.parseString(Files.readString(chat1File, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(2, chat1Json.getAsJsonArray("messages").size());
    }

    @Test
    void perChatDedicatedPersistenceMigrationAndDeleteCleanup(@TempDir Path tempDir) throws Exception {
        // Seed a legacy chats.json to verify seamless migration to chats/<id>.json
        String legacyJson = """
                [
                  {
                    "id": "legacy_chat-1",
                    "title": "Legacy GregTech Notes",
                    "updatedAtMs": 1700000000000,
                    "messages": [
                      {"role": "USER", "content": "How many cupronickel coils for EBF?"},
                      {"role": "ASSISTANT", "content": "16 Cupronickel Coil Blocks in two 3x3 hollow rings."}
                    ]
                  }
                ]
                """;
        Files.writeString(tempDir.resolve("chats.json"), legacyJson, StandardCharsets.UTF_8);

        ClientSessionState state = ClientSessionState.createForTesting(tempDir);
        List<ClientSessionState.ChatSession> sessions = state.getSessions();
        assertEquals(1, sessions.size());
        assertEquals("legacy_chat-1", sessions.get(0).id);

        // Migration wrote dedicated per-chat file
        Path migratedFile = tempDir.resolve("chats").resolve("legacy_chat-1.json");
        assertTrue(Files.isRegularFile(migratedFile));

        // Create a second session, add messages, and reload into a brand-new instance
        ClientSessionState.ChatSession second = state.createNewSession();
        second.title = "Mekanism Fission";
        state.appendMessageToActiveSession(LlmModels.ChatMessage.user("Best coolant for fission reactor?"));

        Path secondFile = tempDir.resolve("chats").resolve(second.id + ".json");
        assertTrue(Files.isRegularFile(secondFile));

        ClientSessionState reloaded = ClientSessionState.createForTesting(tempDir);
        assertEquals(2, reloaded.getSessions().size());

        // Deleting a session removes its dedicated context file
        reloaded.deleteSession("legacy_chat-1");
        assertFalse(Files.exists(migratedFile));
        assertEquals(1, reloaded.getSessions().size());
    }

    @Test
    void readOtherChatsListsAndReadsDedicatedFilesWithBounds(@TempDir Path tempDir) {
        ClientSessionState state = ClientSessionState.createForTesting(tempDir);

        ClientSessionState.ChatSession first = state.getSessions().get(0);
        first.title = "Ore Processing Plan";
        for (int i = 1; i <= 25; i++) {
            state.appendMessageToActiveSession(LlmModels.ChatMessage.user("Step " + i + ": smelt iron ore batch #" + i));
        }
        String firstId = first.id;

        ClientSessionState.ChatSession active = state.createNewSession();
        active.title = "Current Base Build";
        state.appendMessageToActiveSession(LlmModels.ChatMessage.user("Building main storage room"));
        String activeId = active.id;

        // Default / action="list" lists all saved chats and marks active
        String listOut = ClientSessionState.executeReadOtherChatsTool(state, "", "", "", 20);
        assertTrue(listOut.contains(firstId));
        assertTrue(listOut.contains("Ore Processing Plan"));
        assertTrue(listOut.contains("messages=25"));
        assertTrue(listOut.contains("[ACTIVE] id=" + activeId));

        // Read by chat_id is bounded to 20 recent messages (steps 6..25, omitting steps 1..5)
        String byId = ClientSessionState.executeReadOtherChatsTool(state, "read", firstId, "", 50);
        assertTrue(byId.contains("showing 20/25 recent messages"));
        assertTrue(byId.contains("Step 25:"));
        assertTrue(byId.contains("Step 6:"));
        assertFalse(byId.contains("Step 1:"));

        // Read by query finds the other chat by title/content
        String byQuery = ClientSessionState.executeReadOtherChatsTool(state, "", "", "Ore Processing", 5);
        assertTrue(byQuery.contains("id=" + firstId));
        assertTrue(byQuery.contains("showing 5/25 recent messages"));
        assertTrue(byQuery.contains("Step 25:"));
        assertFalse(byQuery.contains("Step 20:"));

        // Verify 4000-char bound on very large chat content
        ClientSessionState.ChatSession huge = state.createNewSession();
        huge.title = "Huge Chat";
        String bigBlock = "A".repeat(1500);
        for (int i = 0; i < 5; i++) {
            state.appendMessageToActiveSession(LlmModels.ChatMessage.user(bigBlock));
        }
        String hugeOut = ClientSessionState.executeReadOtherChatsTool(state, "read", huge.id, "", 20);
        assertTrue(hugeOut.length() <= ClientSessionState.MAX_OTHER_CHAT_CHARS);
        assertTrue(hugeOut.contains("truncated to 4000 chars"));
    }

    @Test
    void pathTraversalIsStrictlyRejected(@TempDir Path tempDir) throws Exception {
        // Place a sensitive file outside chats/ to verify it can never be read
        Path secretFile = tempDir.resolve("secret.json");
        Files.writeString(secretFile, "{\"id\":\"secret\",\"title\":\"TOP SECRET\",\"messages\":[{\"role\":\"USER\",\"content\":\"DO_NOT_LEAK\"}]}", StandardCharsets.UTF_8);

        ClientSessionState state = ClientSessionState.createForTesting(tempDir);

        String[] maliciousIds = {
                "../secret",
                "..\\secret",
                "../../etc/passwd",
                "foo/bar",
                "foo\\bar",
                "..",
                ".",
                "chat id with spaces",
                "chat.json"
        };

        for (String badId : maliciousIds) {
            assertFalse(ClientSessionState.isSafeSessionId(badId), "Should reject unsafe ID: " + badId);
            assertThrows(IllegalArgumentException.class, () -> state.resolveChatContextFile(badId),
                    "resolveChatContextFile should throw for: " + badId);
            String toolRes = ClientSessionState.executeReadOtherChatsTool(state, "read", badId, "", 20);
            assertTrue(toolRes.startsWith("Error:"), "Expected rejection error for: " + badId + ", got: " + toolRes);
            assertFalse(toolRes.contains("DO_NOT_LEAK"), "Must never leak outside file for: " + badId);
        }
    }

    @Test
    void toolRegistryRegistersReadOtherChatsWithoutDuplicatesAndPromptMentionsIt() {
        List<AgentTool> tools = JeaToolRegistry.buildDefaultTools(
                () -> null,
                () -> null,
                () -> null,
                () -> null,
                16,
                25
        );
        Set<String> seen = new HashSet<>();
        for (AgentTool tool : tools) {
            String name = tool.definition().name().toLowerCase(Locale.ROOT);
            assertTrue(seen.add(name), "Duplicate tool name detected: " + name);
        }
        assertTrue(seen.contains("read_other_chats"), "read_other_chats tool must be registered");
        assertTrue(AgentOrchestrator.DEFAULT_SYSTEM_PROMPT.contains("read_other_chats"),
                "DEFAULT_SYSTEM_PROMPT must mention read_other_chats");
    }

    @Test
    void renameSessionUpdatesTitlePersistsToContextFileAndShowsUpInReadOtherChats(@TempDir Path tempDir) throws Exception {
        ClientSessionState state = ClientSessionState.createForTesting(tempDir);

        ClientSessionState.ChatSession first = state.getSessions().get(0);
        String firstId = first.id;
        state.appendMessageToActiveSession(LlmModels.ChatMessage.user("Plan my Mekanism ore quintupling line"));
        first.updatedAtMs = 1000L;

        // Blank, null, or unknown IDs are ignored
        assertFalse(state.renameSession(firstId, "   \r\n\t  "));
        assertFalse(state.renameSession(firstId, null));
        assertFalse(state.renameSession("nonexistent-id", "Valid Title"));

        // Trims and collapses newlines
        assertTrue(state.renameSession(firstId, "  Mekanism\r\n  Ore   5x \n Line  "));
        assertEquals("Mekanism Ore 5x Line", first.title);
        assertTrue(first.updatedAtMs > 1000L);

        // Immediately persisted to <safeId>.json
        Path chatFile = state.resolveChatContextFile(firstId);
        assertTrue(Files.isRegularFile(chatFile));
        JsonObject json = JsonParser.parseString(Files.readString(chatFile, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("Mekanism Ore 5x Line", json.get("title").getAsString());
        assertEquals(first.updatedAtMs, json.get("updatedAtMs").getAsLong());

        // Shows up in read_other_chats (both list and query/read)
        ClientSessionState.ChatSession second = state.createNewSession();
        state.appendMessageToActiveSession(LlmModels.ChatMessage.user("Active build chat"));
        assertNotEquals(firstId, second.id);

        String listOut = ClientSessionState.executeReadOtherChatsTool(state, "list", "", "", 20);
        assertTrue(listOut.contains("id=" + firstId + " | title=\"Mekanism Ore 5x Line\""));

        String readByQuery = ClientSessionState.executeReadOtherChatsTool(state, "read", "", "Mekanism Ore 5x", 10);
        assertTrue(readByQuery.contains("Chat Context: \"Mekanism Ore 5x Line\" (id=" + firstId));

        // Clamps to 40 characters
        String longTitle = "1234567890123456789012345678901234567890EXTRA_CHARS";
        assertTrue(state.renameSession(firstId, longTitle));
        assertEquals(40, first.title.length());
        assertEquals("1234567890123456789012345678901234567890", first.title);

        JsonObject clampedJson = JsonParser.parseString(Files.readString(chatFile, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("1234567890123456789012345678901234567890", clampedJson.get("title").getAsString());
    }
}
