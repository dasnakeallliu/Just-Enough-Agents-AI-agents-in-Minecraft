package com.justenoughagents.safety;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

public final class PendingActionManager {
    public enum ActionType {
        EXECUTE_COMMANDS,
        EXPORT_MCFUNCTION,
        EXPORT_CC_LUA
    }

    public static final class PendingAction {
        private final String id;
        private final ActionType type;
        private final String title;
        private final String targetPathOrComputerId;
        private final String content;
        private final ScriptSafetyClassifier.SafetyReport safetyReport;
        private final Instant createdAt;

        public PendingAction(String id, ActionType type, String title, String targetPathOrComputerId,
                             String content, ScriptSafetyClassifier.SafetyReport safetyReport, Instant createdAt) {
            this.id = id;
            this.type = type;
            this.title = title;
            this.targetPathOrComputerId = targetPathOrComputerId;
            this.content = content;
            this.safetyReport = safetyReport;
            this.createdAt = createdAt;
        }

        public String id() { return id; }
        public ActionType type() { return type; }
        public String title() { return title; }
        public String targetPathOrComputerId() { return targetPathOrComputerId; }
        public String content() { return content; }
        public ScriptSafetyClassifier.SafetyReport safetyReport() { return safetyReport; }
        public Instant createdAt() { return createdAt; }
    }

    private static final PendingActionManager INSTANCE = new PendingActionManager();
    private final Map<String, PendingAction> staged = new LinkedHashMap<String, PendingAction>();
    private final AtomicInteger counter = new AtomicInteger(1);

    private PendingActionManager() {
    }

    public static PendingActionManager getInstance() {
        return INSTANCE;
    }

    public synchronized PendingAction stage(ActionType type, String title, String target, String content,
                                            ScriptSafetyClassifier.SafetyReport report) {
        String id = "act-" + counter.getAndIncrement();
        PendingAction action = new PendingAction(id, type, title, target, content, report, Instant.now());
        staged.put(id, action);
        return action;
    }

    public synchronized List<PendingAction> listAll() {
        return Collections.unmodifiableList(new ArrayList<PendingAction>(staged.values()));
    }

    public synchronized Optional<PendingAction> get(String id) {
        return Optional.ofNullable(staged.get(id));
    }

    public synchronized Optional<PendingAction> consume(String id) {
        return Optional.ofNullable(staged.remove(id));
    }

    public synchronized boolean reject(String id) {
        return staged.remove(id) != null;
    }

    public synchronized void clear() {
        staged.clear();
    }
}
