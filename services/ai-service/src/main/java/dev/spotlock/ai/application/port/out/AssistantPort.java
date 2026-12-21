package dev.spotlock.ai.application.port.out;

public interface AssistantPort {
    String draft(String model, String prompt);
}
