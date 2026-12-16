package com.justenoughagents.api;

import java.nio.file.Path;

@FunctionalInterface
public interface JeaContextProvider {
    String provideContext(Path gameDir);
}
