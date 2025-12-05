package com.lj.aichatapp.services;

import com.lj.aichatapp.models.Message;
import com.lj.aichatapp.models.UserPreferences;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Manager that returns the appropriate provider instance based on preferences.
 */
public class AIServiceManager {

    private final UserPreferences prefs;

    public AIServiceManager(UserPreferences prefs) {
        this.prefs = prefs;
    }

    public AIProvider getProvider() {
        String provider = prefs.getProvider();
        switch (provider.toLowerCase()) {
            case "ollama":
                return new OllamaService(prefs.getOllamaHost(), prefs.getProviderKeys().getOrDefault("ollama", ""));
            case "openrouter":
                return new OpenRouterService(prefs.getProviderKeys().getOrDefault("openrouter", ""));
            case "groq":
                return new GroqService(prefs.getProviderKeys().getOrDefault("groq", ""));
            default:
                return new OllamaService(prefs.getOllamaHost(), prefs.getProviderKeys().getOrDefault("ollama", ""));
        }
    }
    public CompletableFuture<String> sendStream(
            List<Message> messages,
            String model,
            Consumer<String> onChunk,
            Runnable onComplete
    ) {
        // if your provider doesn’t support streaming, fallback
        return CompletableFuture.supplyAsync(() -> {
            String full = send(messages, model).join();
            for (String part : full.split(" ")) {
                onChunk.accept(part + " ");
                try { Thread.sleep(20); } catch (Exception ignored) {}
            }
            onComplete.run();
            return full;
        });
    }


    public CompletableFuture<String> send(List<Message> conversation, String model) {
        return getProvider().sendMessage(conversation, model);
    }
}
