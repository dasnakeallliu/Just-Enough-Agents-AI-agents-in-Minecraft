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

class ChatSessionStorageAndToolTest {

    @TempDir
    Path tempGameDir;

    @AfterEach
    void resetState() {
        ClientSessionState.getInstance().setTestGameDir(null);
    }

    private AgentTool findReadOtherChatsTool() {
        List<AgentTool> tools = JeaToolRegistry.buildDefaultTools(
                () -> null,
                () -> null,
                () -> null,
                () -> null,
                16,
                25
        );
        Set<String> seen = new HashSet<>();
        AgentTool found = null;
        for (AgentTool t : tools) {
            String name = t.definition().name();
            assertTrue(seen.add(name), "Duplicate tool name detected: " + name);
            if ("read_other_chats".equals(name)) {
                found = t;
            }
        }
        assertNotNull(found, "read_other_chats tool must be registered in JeaToolRegistry");
        return found;
    }

    @Test
    void clearActiveSessionContentClearsOnlyActiveChatAndPersistsEmptyDedicatedFile() throws Exception {
        ClientSessionState state = ClientSessionState.getInstance();
        state.setTestGameDir(tempGameDir);

        // Populate first chat session
        String firstId = state.getActiveSessionId();
        ClientSessionState.ChatSession first = state.getSessions().get(0);
        first.title = "AE2 Automation";
        first.messages.add(LlmModels.ChatMessage.user("How do I set up ME P2P tunnels?"));
        first.messages.add(LlmModels.ChatMessage.assistant("Link an input P2P tunnel using a Memory Card."));
        first.lastReportedPromptTokens = 4321;
        state.persistActiveSession();

        // Create and populate second (active) chat session
        ClientSessionState.ChatSession second = state.createNewSession();
        String secondId = second.id;
        assertNotEquals(firstId, secondId);
        second.title = "Mekanism Reactor";
        second.messages.add(LlmModels.ChatMessage.user("Best coolant for fission reactor?"));
        second.messages.add(LlmModels.ChatMessage.assistant("Sodium cooling supports higher burn rates."));
        second.lastReportedPromptTokens = 8765;
        state.persistActiveSession();

        // Clear active session content
        state.clearActiveSessionContent();

        // Active session stays alive with same ID, empty messages, reset reported tokens
        assertEquals(secondId, state.getActiveSessionId());
        assertTrue(state.getChatHistory().isEmpty(), "Active chat messages must be cleared");
        assertEquals(-1, second.lastReportedPromptTokens, "Reported prompt tokens must reset to -1");

        // Dedicated file for cleared active session exists and has empty messages array
        Path secondFile = ClientSessionState.resolveSessionFile(state.getChatsDirPath(), secondId);
        assertTrue(Files.isRegularFile(secondFile), "Dedicated context file must still exist after clear");
        JsonObject secondJson = JsonParser.parseString(Files.readString(secondFile, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(secondId, secondJson.get("id").getAsString());
        assertEquals(0, secondJson.getAsJsonArray("messages").size());
        assertEquals(-1, secondJson.get("lastReportedPromptTokens").getAsInt());

        // First chat remains completely untouched in memory and on disk
        Path firstFile = ClientSessionState.resolveSessionFile(state.getChatsDirPath(), firstId);
        assertTrue(Files.isRegularFile(firstFile));
        JsonObject firstJson = JsonParser.parseString(Files.readString(firstFile, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(2, firstJson.getAsJsonArray("messages").size());
        assertEquals(4321, firstJson.get("lastReportedPromptTokens").getAsInt());
    }

    @Test
    void dedicatedPerChatJsonPersistenceDeletionAndLegacyMigration() throws Exception {
        // Seed a legacy chats.json file before loading
        Path jeaLocal = tempGameDir.resolve("jea_local");
        Files.createDirectories(jeaLocal);
        JsonArray legacyArr = new JsonArray();
        JsonObject legacyObj = new JsonObject();
        legacyObj.addProperty("id", "legacy_01");
        legacyObj.addProperty("title", "Legacy Base Plan");
        legacyObj.addProperty("updatedAtMs", 1700000000000L);
        JsonArray legacyMsgs = new JsonArray();
        JsonObject m1 = new JsonObject();
        m1.addProperty("role", "USER");
        m1.addProperty("content", "Build an iron farm at spawn.");
        legacyMsgs.add(m1);
        legacyObj.add("messages", legacyMsgs);
        legacyArr.add(legacyObj);
        Files.writeString(jeaLocal.resolve("chats.json"), legacyArr.toString(), StandardCharsets.UTF_8);

        ClientSessionState state = ClientSessionState.getInstance();
        state.setTestGameDir(tempGameDir);

        // Loading migrates legacy_01 to its dedicated per-chat file
        List<ClientSessionState.ChatSession> loaded = state.getSessions();
        assertEquals(1, loaded.size());
        assertEquals("legacy_01", loaded.get(0).id);
        Path migratedFile = ClientSessionState.resolveSessionFile(state.getChatsDirPath(), "legacy_01");
        assertTrue(Files.isRegularFile(migratedFile), "Legacy session must be migrated to chats/legacy_01.json");

        // Creating a second session persists its own dedicated file
        ClientSessionState.ChatSession created = state.createNewSession();
        created.messages.add(LlmModels.ChatMessage.user("Hello new session"));
        state.persistActiveSession();
        Path createdFile = ClientSessionState.resolveSessionFile(state.getChatsDirPath(), created.id);
        assertTrue(Files.isRegularFile(createdFile));

        // Deleting legacy_01 deletes its dedicated file
        state.deleteSession("legacy_01");
        assertFalse(Files.exists(migratedFile), "Deleting a session must delete its dedicated JSON file");
        assertTrue(Files.isRegularFile(createdFile), "Other dedicated session files must remain");
    }

    @Test
    void readOtherChatsToolListsAndReadsCrossChatContextWithBounds() throws Exception {
        ClientSessionState state = ClientSessionState.getInstance();
        state.setTestGameDir(tempGameDir);

        // Chat A: 25 messages with long text to verify 20-message & 4000-char caps
        String chatAId = state.getActiveSessionId();
        ClientSessionState.ChatSession chatA = state.getSessions().get(0);
        chatA.title = "GregTech Circuit Line";
        for (int i = 1; i <= 25; i++) {
            chatA.messages.add(LlmModels.ChatMessage.user("Step " + i + ": " + "x".repeat(220)));
        }
        state.persistActiveSession();

        // Chat B: active session
        ClientSessionState.ChatSession chatB = state.createNewSession();
        chatB.title = "Current Base Notes";
        chatB.messages.add(LlmModels.ChatMessage.user("What did we decide about circuits in the other chat?"));
        state.persistActiveSession();

        AgentTool tool = findReadOtherChatsTool();

        // 1. Default (blank action/chat_id/query) lists all chats and marks active
        String listResult = tool.execute(new JsonObject());
        assertTrue(listResult.contains("id=" + chatAId));
        assertTrue(listResult.contains("GregTech Circuit Line"));
        assertTrue(listResult.contains("messages=25"));
        assertTrue(listResult.contains("id=" + chatB.id));
        assertTrue(listResult.contains("[ACTIVE]"));

        // 2. Read Chat A by chat_id directly from dedicated storage, bounded to 20 msgs / 4000 chars
        JsonObject readByIdArgs = new JsonObject();
        readByIdArgs.addProperty("action", "read");
        readByIdArgs.addProperty("chat_id", chatAId);
        String readResult = tool.execute(readByIdArgs);
        assertTrue(readResult.contains("Chat [" + chatAId + "]"));
        assertTrue(readResult.contains("Showing latest 20 of 25 messages; 5 earlier omitted"));
        assertFalse(readResult.contains("Step 1:"), "Earlier messages beyond 20 must be omitted");
        assertTrue(readResult.length() <= ClientSessionState.MAX_CROSS_CHAT_CHARS,
                "Output must be bounded to <= 4000 chars, got " + readResult.length());

        // 3. Read Chat A via query (even without explicit action='read')
        JsonObject readByQueryArgs = new JsonObject();
        readByQueryArgs.addProperty("query", "GregTech");
        String queryResult = tool.execute(readByQueryArgs);
        assertTrue(queryResult.contains("Chat [" + chatAId + "]"));
        assertTrue(queryResult.contains("GregTech Circuit Line"));

        // 4. System prompt mentions read_other_chats
        assertTrue(AgentOrchestrator.DEFAULT_SYSTEM_PROMPT.contains("read_other_chats"));
    }

    @Test
    void pathTraversalIsRejectedInResolverAndTool() throws Exception {
        ClientSessionState state = ClientSessionState.getInstance();
        state.setTestGameDir(tempGameDir);
        Path chatsDir = state.getChatsDirPath();

        // Plant a sensitive sibling file outside jea_local/chats/
        Path secretFile = tempGameDir.resolve("jea_local").resolve("secret.json");
        Files.createDirectories(secretFile.getParent());
        Files.writeString(secretFile, "{\"secret\":\"DO_NOT_LEAK\"}", StandardCharsets.UTF_8);

        // Direct resolver rejections
        assertThrows(IllegalArgumentException.class, () -> ClientSessionState.resolveSessionFile(chatsDir, "../secret"));
        assertThrows(IllegalArgumentException.class, () -> ClientSessionState.resolveSessionFile(chatsDir, "..\\secret"));
        assertThrows(IllegalArgumentException.class, () -> ClientSessionState.resolveSessionFile(chatsDir, "/etc/passwd"));
        assertThrows(IllegalArgumentException.class, () -> ClientSessionState.resolveSessionFile(chatsDir, "sub/chat"));
        assertThrows(IllegalArgumentException.class, () -> ClientSessionState.resolveSessionFile(chatsDir, ".."));
        assertThrows(IllegalArgumentException.class, () -> ClientSessionState.resolveSessionFile(chatsDir, ""));

        // Tool-level rejection
        AgentTool tool = findReadOtherChatsTool();
        for (String badId : List.of("../secret", "..\\secret", "../jea_local/secret", "/etc/passwd", "a/b")) {
            JsonObject args = new JsonObject();
            args.addProperty("action", "read");
            args.addProperty("chat_id", badId);
            String res = tool.execute(args);
            assertTrue(res.startsWith("Error: Invalid chat_id"), "Must reject traversal chat_id: " + badId + " -> " + res);
            assertFalse(res.contains("DO_NOT_LEAK"), "Must never leak content from sibling file");
        }
    }

    @Test
    void renameSessionNormalizesPersistsAndShowsUpInReadOtherChats() throws Exception {
        ClientSessionState state = ClientSessionState.getInstance();
        state.setTestGameDir(tempGameDir);

        String chatId = state.getActiveSessionId();
        ClientSessionState.ChatSession chat = state.getSessions().get(0);
        chat.messages.add(LlmModels.ChatMessage.user("Plan the GregTech blast furnace setup."));
        chat.updatedAtMs = 1000L;
        state.persistActiveSession();

        // Blank / whitespace-only rename is ignored
        assertFalse(state.renameSession(chatId, "   \r\n  "));
        assertEquals("New Chat", chat.title);
        assertEquals(1000L, chat.updatedAtMs);

        // Newlines collapsed, trimmed, and clamped to 40 chars
        assertTrue(state.renameSession(chatId, "  EBF\r\nPower\nGrid  "));
        assertEquals("EBF Power Grid", chat.title);
        assertTrue(chat.updatedAtMs > 1000L, "updatedAtMs must advance on rename");

        Path dedicatedFile = ClientSessionState.resolveSessionFile(state.getChatsDirPath(), chatId);
        assertTrue(Files.isRegularFile(dedicatedFile));
        JsonObject diskJson = JsonParser.parseString(Files.readString(dedicatedFile, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("EBF Power Grid", diskJson.get("title").getAsString());

        // Long title clamped to <= 40 chars
        String longTitle = "1234567890123456789012345678901234567890EXTRA";
        assertTrue(state.renameSession(chatId, longTitle));
        assertEquals(40, chat.title.length());
        assertEquals("1234567890123456789012345678901234567890", chat.title);

        // Rename back to a clean searchable title and verify read_other_chats sees it
        assertTrue(state.renameSession(chatId, "Fusion Reactor Plan"));
        ClientSessionState.ChatSession second = state.createNewSession();
        second.messages.add(LlmModels.ChatMessage.user("Active chat message"));
        state.persistActiveSession();

        AgentTool tool = findReadOtherChatsTool();
        String listOut = tool.execute(new JsonObject());
        assertTrue(listOut.contains("id=" + chatId));
        assertTrue(listOut.contains("Fusion Reactor Plan"));

        JsonObject queryArgs = new JsonObject();
        queryArgs.addProperty("query", "Fusion Reactor Plan");
        String queryOut = tool.execute(queryArgs);
        assertTrue(queryOut.contains("Chat [" + chatId + "]"));
        assertTrue(queryOut.contains("Fusion Reactor Plan"));
    }
}
