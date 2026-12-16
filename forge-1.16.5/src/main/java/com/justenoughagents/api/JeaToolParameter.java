package com.justenoughagents.api;

public final class JeaToolParameter {
    private final String name, type, description;
    private final boolean required;

    public JeaToolParameter(String name, String type, String description, boolean required) {
        this.name = name; this.type = type; this.description = description; this.required = required;
    }
    public String name() { return name; }
    public String type() { return type; }
    public String description() { return description; }
    public boolean required() { return required; }
}
