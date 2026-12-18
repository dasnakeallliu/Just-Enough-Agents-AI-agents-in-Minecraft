package com.justenoughagents.network;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.justenoughagents.agent.AgentTool;
import com.justenoughagents.agent.JeaToolRegistry;
import com.justenoughagents.llm.LlmModels;
import org.junit.jupiter.api.AfterEach;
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

class ChatContextStorageAndClearTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        ClientSessionState.getInstance().resetForTesting(null);
    }

    @Test
    void clearActiveSessionContentClearsActiveOnlyAndPersistsEmptyDedicatedFile() throws Exception {
        ClientSessionState state = ClientSessionState.getInstance();
        state.resetForTesting(tempDir);

        ClientSessionState.ChatSession chatA = state.getSessions().get(0);
        chatA.title = "AE2 Setup";
        chatA.messages.add(LlmModels.ChatMessage.user("How do I build an ME Controller?"));
        chatA.messages.add(LlmModels.ChatMessage.assistant("Use fluix crystals and sky stone."));
        chatA.lastPromptTokens = 2450;
        chatA.lastPromptMessageCount = 2;
        state.saveAllSessionsNow();

        ClientSessionState.ChatSession chatB = state.createNewSession();
        chatB.title = "GregTech EBF";
        chatB.messages.add(LlmModels.ChatMessage.user("How many cupronickel coils for EBF?"));
        chatB.messages.add(LlmModels.ChatMessage.assistant("You need 16 coil blocks."));
        chatB.lastPromptTokens = 5120;
        chatB.lastPromptMessageCount = 2;
        state.saveAllSessionsNow();

        assertEquals(chatB.id, state.getActiveSessionId());

        // Clear active session (chatB)
        state.clearActiveSessionContent();

        // Active session stays alive with same ID, empty messages, reset prompt tokens
        assertEquals(chatB.id, state.getActiveSessionId());
        assertTrue(state.getChatHistory().isEmpty());
        assertEquals(-1, chatB.lastPromptTokens);
        assertEquals(0, chatB.lastPromptMessageCount);
        assertEquals(2, state.getSessions().size());

        // Dedicated file for chatB exists and has empty messages array
        Path chatBFile = ClientSessionState.resolveSessionFile(tempDir, chatB.id);
        assertTrue(Files.isRegularFile(chatBFile));
        JsonObject chatBJson = JsonParser.parseString(Files.readString(chatBFile, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(chatB.id, chatBJson.get("id").getAsString());
        assertEquals(0, chatBJson.getAsJsonArray("messages").size());

        // Other chat (chatA) is completely untouched in memory and on disk
        assertEquals(2, chatA.messages.size());
        assertEquals(2450, chatA.lastPromptTokens);
        Path chatAFile = ClientSessionState.resolveSessionFile(tempDir, chatA.id);
        assertTrue(Files.isRegularFile(chatAFile));
        JsonObject chatAJson = JsonParser.parseString(Files.readString(chatAFile, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(2, chatAJson.getAsJsonArray("messages").size());
    }

    @Test
    void perChatPersistenceMigratesLegacyChatsAndDeletesFileOnSessionDelete() throws Exception {
        // Seed legacy jea_local/chats.json
        Path legacyFile = tempDir.resolve("jea_local").resolve("chats.json");
        Files.createDirectories(legacyFile.getParent());
        String legacyJson = """
                [
                  {
                    "id": "legacy_01",
                    "title": "Legacy Storage Plan",
                    "updatedAtMs": 1700000001000,
                    "messages": [
                      { "role": "USER", "content": "Where are my diamonds?" },
                      { "role": "ASSISTANT", "content": "In your AE2 drive." }
                    ]
                  }
                ]
                """;
        Files.writeString(legacyFile, legacyJson, StandardCharsets.UTF_8);

        ClientSessionState state = ClientSessionState.getInstance();
        state.resetForTesting(tempDir);

        List<ClientSessionState.ChatSession> loaded = state.getSessions();
        assertEquals(1, loaded.size());
        assertEquals("legacy_01", loaded.get(0).id);
        assertEquals(2, loaded.get(0).messages.size());

        // Migrated dedicated file should exist
        Path dedicatedLegacy = ClientSessionState.resolveSessionFile(tempDir, "legacy_01");
        assertTrue(Files.isRegularFile(dedicatedLegacy));

        // Create a second session and delete the legacy one
        ClientSessionState.ChatSession second = state.createNewSession();
        second.title = "Second Chat";
        second.messages.add(LlmModels.ChatMessage.user("Hello"));
        state.saveAllSessionsNow();

        state.deleteSession("legacy_01");
        assertFalse(Files.exists(dedicatedLegacy), "Dedicated file must be deleted when session is deleted");
        assertTrue(Files.isRegularFile(ClientSessionState.resolveSessionFile(tempDir, second.id)));
    }

    @Test
    void readOtherChatsToolListsReadsAndEnforcesBoundsWithoutDuplicates() {
        ClientSessionState state = ClientSessionState.getInstance();
        state.resetForTesting(tempDir);

        ClientSessionState.ChatSession chat1 = state.getSessions().get(0);
        chat1.title = "Reactor Design";
        for (int i = 1; i <= 25; i++) {
            chat1.messages.add(LlmModels.ChatMessage.user("Step " + i + ": " + "x".repeat(220)));
        }
        state.saveAllSessionsNow();

        ClientSessionState.ChatSession chat2 = state.createNewSession();
        chat2.title = "Current Quest";
        chat2.messages.add(LlmModels.ChatMessage.user("Check my other reactor chat"));
        state.saveAllSessionsNow();

        List<AgentTool> tools = JeaToolRegistry.buildDefaultTools(
                () -> null, () -> null, () -> null, () -> null, 16, 25
        );
        Set<String> names = new HashSet<>();
        AgentTool readOtherChatsTool = null;
        for (AgentTool t : tools) {
            String name = t.definition().name().toLowerCase(Locale.ROOT);
            assertTrue(names.add(name), "Duplicate tool name: " + name);
            if ("read_other_chats".equals(name)) {
                readOtherChatsTool = t;
            }
        }
        assertNotNull(readOtherChatsTool, "read_other_chats tool must be registered");

        // 1. Default list action (empty args)
        String listOut = readOtherChatsTool.execute(new JsonObject());
        assertTrue(listOut.contains(chat1.id));
        assertTrue(listOut.contains("Reactor Design"));
        assertTrue(listOut.contains(chat2.id + " [ACTIVE]"));

        // 2. Read by chat_id (bounded to max 20 recent messages & 4000 chars)
        JsonObject readByIdArgs = new JsonObject();
        readByIdArgs.addProperty("action", "read");
        readByIdArgs.addProperty("chat_id", chat1.id);
        readByIdArgs.addProperty("limit", 50);
        String readOut = readOtherChatsTool.execute(readByIdArgs);
        assertTrue(readOut.contains("Reactor Design"));
        assertTrue(readOut.contains("Showing latest 20 of 25 messages"));
        assertFalse(readOut.contains("Step 1:"), "Oldest messages beyond 20 must be omitted");
        assertTrue(readOut.length() <= ClientSessionState.MAX_CROSS_CHAT_CHARS);

        // 3. Read by query substring
        JsonObject readByQueryArgs = new JsonObject();
        readByQueryArgs.addProperty("query", "reactor");
        String queryOut = readOtherChatsTool.execute(readByQueryArgs);
        assertTrue(queryOut.contains("Chat [" + chat1.id + "]"));
        assertTrue(queryOut.contains("Reactor Design"));
    }

    @Test
    void pathTraversalIsStrictlyRejected() throws Exception {
        // Place a decoy secret file outside jea_local/chats/
        Path secretFile = tempDir.resolve("jea_local").resolve("secret.json");
        Files.createDirectories(secretFile.getParent());
        Files.writeString(secretFile, "{\"id\":\"secret\",\"title\":\"TOP SECRET\",\"messages\":[]}", StandardCharsets.UTF_8);

        assertThrows(IllegalArgumentException.class, () -> ClientSessionState.resolveSessionFile(tempDir, "../secret"));
        assertThrows(IllegalArgumentException.class, () -> ClientSessionState.resolveSessionFile(tempDir, "..\\secret"));
        assertThrows(IllegalArgumentException.class, () -> ClientSessionState.resolveSessionFile(tempDir, "sub/chat"));
        assertThrows(IllegalArgumentException.class, () -> ClientSessionState.resolveSessionFile(tempDir, ".."));
        assertThrows(IllegalArgumentException.class, () -> ClientSessionState.resolveSessionFile(tempDir, "bad.id"));
        assertThrows(IllegalArgumentException.class, () -> ClientSessionState.resolveSessionFile(tempDir, ""));

        ClientSessionState state = ClientSessionState.getInstance();
        state.resetForTesting(tempDir);

        String err1 = state.executeReadOtherChats("read", "../secret", "", 20);
        assertTrue(err1.contains("Invalid chat_id") || err1.contains("rejected"));
        assertFalse(err1.contains("TOP SECRET"));

        String err2 = state.executeReadOtherChats("read", "..\\secret", "", 20);
        assertTrue(err2.contains("Invalid chat_id") || err2.contains("rejected"));
        assertFalse(err2.contains("TOP SECRET"));
    }

    @Test
    void renameSessionUpdatesTitlePersistsToDedicatedFileAndAppearsInReadOtherChats() throws Exception {
        ClientSessionState state = ClientSessionState.getInstance();
        state.resetForTesting(tempDir);

        ClientSessionState.ChatSession chat1 = state.getSessions().get(0);
        chat1.title = "Original Chat";
        chat1.messages.add(LlmModels.ChatMessage.user("Plan my Mekanism fission reactor"));
        chat1.updatedAtMs = 1_000L;
        state.saveAllSessionsNow();

        ClientSessionState.ChatSession chat2 = state.createNewSession();
        chat2.title = "Active Chat";
        chat2.messages.add(LlmModels.ChatMessage.user("Second thread"));
        state.saveAllSessionsNow();

        // Blank / whitespace-only rename is ignored
        assertFalse(state.renameSession(chat1.id, "   \n\t  "));
        assertEquals("Original Chat", chat1.title);
        assertEquals(1_000L, chat1.updatedAtMs);

        // Normal rename with leading/trailing whitespace and newlines collapses and trims
        assertTrue(state.renameSession(chat1.id, "  Mekanism\nFission\r\nSetup  "));
        assertEquals("Mekanism Fission Setup", chat1.title);
        assertTrue(chat1.updatedAtMs > 1_000L);

        // Immediately persisted to <gameDir>/jea_local/chats/<safeId>.json
        Path chat1File = ClientSessionState.resolveSessionFile(tempDir, chat1.id);
        assertTrue(Files.isRegularFile(chat1File));
        JsonObject chat1Json = JsonParser.parseString(Files.readString(chat1File, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("Mekanism Fission Setup", chat1Json.get("title").getAsString());
        assertEquals(chat1.updatedAtMs, chat1Json.get("updatedAtMs").getAsLong());

        // Appears in read_other_chats (both list and query)
        String listOut = state.executeReadOtherChats("list", "", "", 20);
        assertTrue(listOut.contains("Mekanism Fission Setup"));
        assertFalse(listOut.contains("Original Chat"));

        String queryOut = state.executeReadOtherChats("read", "", "Mekanism Fission", 20);
        assertTrue(queryOut.contains("Chat [" + chat1.id + "]: Mekanism Fission Setup"));

        // Long title is clamped to 40 characters
        String longTitle = "1234567890123456789012345678901234567890EXTRA";
        assertTrue(state.renameSession(chat1.id, longTitle));
        assertEquals(40, chat1.title.length());
        assertEquals("1234567890123456789012345678901234567890", chat1.title);
        JsonObject clampedJson = JsonParser.parseString(Files.readString(chat1File, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(chat1.title, clampedJson.get("title").getAsString());
    }
}
