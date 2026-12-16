package com.justenoughagents.config;

import net.minecraftforge.common.ForgeConfigSpec;

public final class JeaServerConfig {
    public static final ForgeConfigSpec SPEC;

    public static final ForgeConfigSpec.IntValue REQUIRED_OP_LEVEL;
    public static final ForgeConfigSpec.IntValue MAX_COMMANDS_PER_BATCH;
    public static final ForgeConfigSpec.IntValue STORAGE_SCAN_RADIUS;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
        b.push("safety");
        REQUIRED_OP_LEVEL = b.comment("Minimum OP level required to execute commands or write scripts").defineInRange("requiredOpLevel", 2, 0, 4);
        MAX_COMMANDS_PER_BATCH = b.comment("Maximum commands executed in one batch").defineInRange("maxCommandsPerBatch", 25, 1, 200);
        STORAGE_SCAN_RADIUS = b.comment("Radius in blocks to scan nearby chests/containers").defineInRange("storageScanRadius", 16, 4, 32);
        b.pop();
        SPEC = b.build();
    }

    private JeaServerConfig() {
    }
}
