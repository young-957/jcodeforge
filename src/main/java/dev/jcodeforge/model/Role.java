package dev.jcodeforge.model;

public enum Role {
    USER("user"),
    ASSISTANT("assistant");

    private final String apiValue;

    Role(String apiValue) {
        this.apiValue = apiValue;
    }

    public String apiValue() {
        return apiValue;
    }
}

