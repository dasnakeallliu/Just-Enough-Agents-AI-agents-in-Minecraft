package com.justenoughagents.safety;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Human-in-the-loop approval queue for all AI-proposed file exports and command executions.
 * Nothing is written to world folders or executed until the player explicitly approves via GUI or /jea approve <id>.
 */
public final class PendingActionManager {
    public enum ActionType {
        EXPORT_MCFUNCTION("Export .mcfunction"),
        EXPORT_CC_LUA("Export CC Lua"),
        EXECUTE_COMMANDS("Execute MC Commands");

        private final String displayName;

        ActionType(String displayName) {
            this.displayName = displayName;
        }

        public String getDisplayName() {
            return displayName;
        }
    }

    public record PendingAction(
            String id,
            ActionType type,
            String title,
            String targetPathOrComputerId,
            String content,
            ScriptSafetyClassifier.SafetyReport safetyReport,
            Instant createdAt
    ) {
        public boolean isExpired() {
            return Instant.now().isAfter(createdAt.plusSeconds(600));
        }
    }

    private static final PendingActionManager INSTANCE = new PendingActionManager();
    private final Map<String, PendingAction> actions = new ConcurrentHashMap<>();

    private PendingActionManager() {
    }

    public static PendingActionManager getInstance() {
        return INSTANCE;
    }

    public PendingAction stage(
            ActionType type,
            String title,
            String targetPathOrComputerId,
            String content,
            ScriptSafetyClassifier.SafetyReport safetyReport
    ) {
        purgeExpired();
        String id = "JEA-" + UUID.randomUUID().toString().substring(0, 4).toUpperCase();
        PendingAction action = new PendingAction(
                id,
                type,
                title,
                targetPathOrComputerId == null ? "" : targetPathOrComputerId,
                content == null ? "" : content,
                safetyReport,
                Instant.now()
        );
        actions.put(id, action);
        return action;
    }

    public Optional<PendingAction> get(String id) {
        if (id == null) return Optional.empty();
        purgeExpired();
        PendingAction found = actions.get(id.trim().toUpperCase());
        if (found == null) {
            found = actions.get("JEA-" + id.trim().toUpperCase());
        }
        return Optional.ofNullable(found);
    }

    public Optional<PendingAction> consume(String id) {
        Optional<PendingAction> found = get(id);
        found.ifPresent(a -> actions.remove(a.id()));
        return found;
    }

    public boolean reject(String id) {
        return consume(id).isPresent();
    }

    public List<PendingAction> listAll() {
        purgeExpired();
        return new ArrayList<>(actions.values());
    }

    public void clearAll() {
        actions.clear();
    }

    private void purgeExpired() {
        actions.entrySet().removeIf(e -> e.getValue().isExpired());
    }
}
