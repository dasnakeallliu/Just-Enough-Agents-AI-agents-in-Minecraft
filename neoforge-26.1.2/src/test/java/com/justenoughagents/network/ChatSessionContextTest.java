package com.justenoughagents.network;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.justenoughagents.agent.AgentOrchestrator;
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
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ChatSessionContextTest {

    @TempDir
    Path tempGameDir;

    @AfterEach
    void resetState() {
        ClientSessionState.getInstance().setGameDirForTesting(null);
    }

    @Test
    void clearActiveSessionContentClearsOnlyActiveSessionAndPersistsEmptyContextFile() throws Exception {
        ClientSessionState state = ClientSessionState.getInstance();
        state.setGameDirForTesting(tempGameDir);

        // Populate first session
        ClientSessionState.ChatSession chatA = state.getSessions().get(0);
        chatA.title = "AE2 Network Plan";
        chatA.messages.add(LlmModels.ChatMessage.user("How do I build an ME Controller?"));
        chatA.messages.add(LlmModels.ChatMessage.assistant("Use 4 Fluix Crystals, 4 Sky Stone Blocks, and 1 Engineering Processor."));
        chatA.lastReportedPromptTokens = 1234;
        chatA.lastReportedMessageCount = 2;
        state.persistSessionNow(chatA);

        // Create second session (becomes active)
        ClientSessionState.ChatSession chatB = state.createNewSession();
        String chatBId = chatB.id;
        chatB.title = "Nether Fortress";
        chatB.messages.add(LlmModels.ChatMessage.user("Where do Blaze Spawners generate?"));
        chatB.messages.add(LlmModels.ChatMessage.assistant("Inside Nether Fortresses."));
        chatB.lastReportedPromptTokens = 987;
        chatB.lastReportedMessageCount = 2;
        state.persistSessionNow(chatB);

        // Clear active session content (chatB)
        state.clearActiveSessionContent();

        // Active session stays alive with same ID, empty messages, and reset token counters
        assertEquals(chatBId, state.getActiveSessionId());
        assertTrue(state.getChatHistory().isEmpty());
        assertEquals(-1, chatB.lastReportedPromptTokens);
        assertEquals(0, chatB.lastReportedMessageCount);

        // Dedicated file for chatB exists and persists empty messages array
        Path chatBFile = ClientSessionState.resolveSessionContextFile(state.getChatsDirPath(), chatBId);
        assertTrue(Files.isRegularFile(chatBFile));
        JsonObject persistedB = JsonParser.parseString(Files.readString(chatBFile, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(chatBId, persistedB.get("id").getAsString());
        assertEquals(0, persistedB.getAsJsonArray("messages").size());

        // Other chat (chatA) is untouched
        assertEquals(2, chatA.messages.size());
        assertEquals(1234, chatA.lastReportedPromptTokens);
        Path chatAFile = ClientSessionState.resolveSessionContextFile(state.getChatsDirPath(), chatA.id);
        assertTrue(Files.isRegularFile(chatAFile));
        JsonObject persistedA = JsonParser.parseString(Files.readString(chatAFile, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(2, persistedA.getAsJsonArray("messages").size());
    }

    @Test
    void dedicatedPerChatPersistenceMigrationAndDeletionWorkSeamlessly() throws Exception {
        // Seed a legacy chats.json file
        Path jeaLocal = tempGameDir.resolve("jea_local");
        Files.createDirectories(jeaLocal);
        JsonArray legacyArr = new JsonArray();
        JsonObject legacySession = new JsonObject();
        legacySession.addProperty("id", "legacy01");
        legacySession.addProperty("title", "Legacy Iron Farm");
        legacySession.addProperty("updatedAtMs", 1700000000000L);
        JsonArray legacyMsgs = new JsonArray();
        JsonObject m1 = new JsonObject();
        m1.addProperty("role", "USER");
        m1.addProperty("content", "How many villagers for an iron farm?");
        legacyMsgs.add(m1);
        legacySession.add("messages", legacyMsgs);
        legacyArr.add(legacySession);
        Files.writeString(jeaLocal.resolve("chats.json"), legacyArr.toString(), StandardCharsets.UTF_8);

        ClientSessionState state = ClientSessionState.getInstance();
        state.setGameDirForTesting(tempGameDir);

        List<ClientSessionState.ChatSession> loaded = state.getSessions();
        assertEquals(1, loaded.size());
        assertEquals("legacy01", loaded.get(0).id);
        assertEquals("Legacy Iron Farm", loaded.get(0).title);
        assertEquals(1, loaded.get(0).messages.size());

        // Verify automatic migration created dedicated file
        Path migratedFile = jeaLocal.resolve("chats").resolve("legacy01.json");
        assertTrue(Files.isRegularFile(migratedFile), "Legacy session must be migrated to dedicated per-chat file");

        // Create a second session, then delete legacy01 and verify its dedicated file is removed
        ClientSessionState.ChatSession second = state.createNewSession();
        assertNotEquals("legacy01", second.id);
        state.deleteSession("legacy01");
        assertFalse(Files.exists(migratedFile), "Deleting a session must delete its dedicated per-chat JSON file");
    }

    @Test
    void readOtherChatsToolListsReadsAndEnforcesBounds() {
        ClientSessionState state = ClientSessionState.getInstance();
        state.setGameDirForTesting(tempGameDir);

        // Chat 1 with 25 long messages (exceeds 20 messages and 4000 chars)
        ClientSessionState.ChatSession chat1 = state.getSessions().get(0);
        chat1.title = "Mekanism Reactor";
        for (int i = 1; i <= 25; i++) {
            chat1.messages.add(LlmModels.ChatMessage.user("Step " + i + ": " + "x".repeat(250)));
        }
        state.persistSessionNow(chat1);

        // Chat 2 (active)
        ClientSessionState.ChatSession chat2 = state.createNewSession();
        chat2.title = "Base Layout";
        chat2.messages.add(LlmModels.ChatMessage.user("Plan my storage room"));
        state.persistSessionNow(chat2);

        // Verify tool registration (no duplicates) & system prompt mention
        List<AgentTool> tools = JeaToolRegistry.buildDefaultTools(() -> null, () -> null, () -> null, () -> null, 16, 25);
        Set<String> seen = new HashSet<>();
        AgentTool readOtherChatsTool = null;
        for (AgentTool t : tools) {
            String name = t.definition().name();
            assertTrue(seen.add(name), "Duplicate tool name: " + name);
            if ("read_other_chats".equals(name)) {
                readOtherChatsTool = t;
            }
        }
        assertNotNull(readOtherChatsTool, "read_other_chats tool must be registered");
        assertTrue(AgentOrchestrator.DEFAULT_SYSTEM_PROMPT.contains("read_other_chats"));

        // Default action (blank chat_id & query) lists all chats and marks active
        String listOut = readOtherChatsTool.execute(new JsonObject());
        assertTrue(listOut.contains(chat1.id));
        assertTrue(listOut.contains("Mekanism Reactor"));
        assertTrue(listOut.contains(chat2.id + " [ACTIVE]"));

        // Read by chat_id reads from dedicated storage and enforces <= 20 messages & <= 4000 chars
        JsonObject readByIdArgs = new JsonObject();
        readByIdArgs.addProperty("action", "read");
        readByIdArgs.addProperty("chat_id", chat1.id);
        readByIdArgs.addProperty("max_messages", 50);
        String readByIdOut = readOtherChatsTool.execute(readByIdArgs);
        assertTrue(readByIdOut.contains("Mekanism Reactor"));
        assertTrue(readByIdOut.contains("showing last 20"));
        assertFalse(readByIdOut.contains("Step 1:"), "Older messages beyond last 20 must be omitted");
        assertTrue(readByIdOut.contains("Step 6:"), "Recent messages within last 20 must be included");
        assertTrue(readByIdOut.length() <= ClientSessionState.MAX_READ_OTHER_CHAT_CHARS,
                "Output must be strictly bounded to 4000 chars, was " + readByIdOut.length());

        // Read by query (without explicit action) reads matching other chat
        JsonObject readByQueryArgs = new JsonObject();
        readByQueryArgs.addProperty("query", "Mekanism");
        String readByQueryOut = readOtherChatsTool.execute(readByQueryArgs);
        assertTrue(readByQueryOut.contains("Mekanism Reactor"));
    }

    @Test
    void pathTraversalIsRejectedStrictly() {
        ClientSessionState state = ClientSessionState.getInstance();
        state.setGameDirForTesting(tempGameDir);
        Path chatsDir = state.getChatsDirPath();

        // Direct resolver rejects path traversal and invalid chars
        assertThrows(IllegalArgumentException.class, () -> ClientSessionState.resolveSessionContextFile(chatsDir, "../chats"));
        assertThrows(IllegalArgumentException.class, () -> ClientSessionState.resolveSessionContextFile(chatsDir, "..\\secret"));
        assertThrows(IllegalArgumentException.class, () -> ClientSessionState.resolveSessionContextFile(chatsDir, "sub/dir"));
        assertThrows(IllegalArgumentException.class, () -> ClientSessionState.resolveSessionContextFile(chatsDir, "foo.json"));
        assertThrows(IllegalArgumentException.class, () -> ClientSessionState.resolveSessionContextFile(chatsDir, ""));

        // Sanitizer strips unsafe chars
        assertEquals("secret", ClientSessionState.sanitizeSessionId("../secret"));
        assertEquals("abc_123-Z", ClientSessionState.sanitizeSessionId("abc_123-Z"));

        // Tool execution rejects path traversal attempts cleanly
        String traversalRes1 = state.readOtherChats("read", "../chats", "", 20);
        assertTrue(traversalRes1.toLowerCase().contains("invalid chat_id"));
        String traversalRes2 = state.readOtherChats("read", "..\\..\\windows\\win.ini", "", 20);
        assertTrue(traversalRes2.toLowerCase().contains("invalid chat_id"));
    }

    @Test
    void renameSessionUpdatesTitlePersistsToFileAndAppearsInReadOtherChats() throws Exception {
        ClientSessionState state = ClientSessionState.getInstance();
        state.setGameDirForTesting(tempGameDir);

        ClientSessionState.ChatSession chat1 = state.getSessions().get(0);
        chat1.title = "Original Chat";
        chat1.updatedAtMs = 1000L;
        chat1.messages.add(LlmModels.ChatMessage.user("How do I automate Certus Quartz?"));
        state.persistSessionNow(chat1);

        // Blank or whitespace-only titles are ignored
        assertFalse(state.renameSession(chat1.id, "   \n\t  "));
        assertEquals("Original Chat", chat1.title);
        assertEquals(1000L, chat1.updatedAtMs);

        // Trims, collapses newlines, updates updatedAtMs, and persists immediately to <safeId>.json
        assertTrue(state.renameSession(chat1.id, "  AE2 Certus\n\rAutomation  "));
        assertEquals("AE2 Certus Automation", chat1.title);
        assertTrue(chat1.updatedAtMs > 1000L);

        Path chat1File = ClientSessionState.resolveSessionContextFile(state.getChatsDirPath(), chat1.id);
        assertTrue(Files.isRegularFile(chat1File));
        JsonObject persisted = JsonParser.parseString(Files.readString(chat1File, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("AE2 Certus Automation", persisted.get("title").getAsString());
        assertEquals(chat1.updatedAtMs, persisted.get("updatedAtMs").getAsLong());

        // Long titles are clamped to 40 chars
        String longTitle = "1234567890123456789012345678901234567890EXTRA_CHARS";
        assertTrue(state.renameSession(chat1.id, longTitle));
        assertEquals(40, chat1.title.length());
        assertEquals("1234567890123456789012345678901234567890", chat1.title);

        // Rename again to a clear queryable title and verify read_other_chats reflects it
        assertTrue(state.renameSession(chat1.id, "GregTech Blast Furnace"));
        ClientSessionState.ChatSession chat2 = state.createNewSession();
        chat2.messages.add(LlmModels.ChatMessage.user("Active chat"));
        state.persistSessionNow(chat2);

        String listOut = state.readOtherChats("list", "", "", 20);
        assertTrue(listOut.contains("GregTech Blast Furnace"), "Renamed title must appear in read_other_chats list");

        String readByIdOut = state.readOtherChats("read", chat1.id, "", 20);
        assertTrue(readByIdOut.contains("GregTech Blast Furnace"), "Renamed title must appear when reading by chat_id");

        String readByQueryOut = state.readOtherChats("read", "", "GregTech Blast", 20);
        assertTrue(readByQueryOut.contains("GregTech Blast Furnace"), "Renamed title must be searchable by query");
    }
}
