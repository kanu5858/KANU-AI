package com.lj.aichatapp.services;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lj.aichatapp.models.Message;
import com.lj.aichatapp.models.MessageRole;
import java.io.IOException;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;

/**
 * Basic Ollama client talking to local Ollama HTTP server. Ollama default:
 * http://localhost:11434
 */
public class OllamaService implements AIProvider {

    private final HttpClient http = HttpClient.newHttpClient();
    private final String baseUrl;
    private final String apiKey;
    private final ObjectMapper mapper = new ObjectMapper();

    public OllamaService(String baseUrl) {
        this(baseUrl, "");
    }

    public OllamaService(String baseUrl, String apiKey) {
        this.baseUrl = baseUrl;
        this.apiKey = apiKey != null ? apiKey : "";
    }

    @Override
    public CompletableFuture<String> sendMessage(List<Message> conversation, String model) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                // Build the conversation in the format Ollama expects
                StringBuilder promptBuilder = new StringBuilder();
                for (Message m : conversation) {
                    String role = m.getRole() == MessageRole.USER ? "user" : "assistant";
                    promptBuilder.append(role).append(": ").append(m.getContent()).append("\n");
                }
                // Add the final "assistant:" to indicate we want a response
                promptBuilder.append("assistant: ");

                String prompt = promptBuilder.toString();

                // Create the payload according to Ollama's API — use qwen:4b as requested
                String jsonPayload;
                try {
                    jsonPayload = mapper.createObjectNode()
                            .put("model", "qwen:4b")
                            .put("prompt", prompt)
                            .put("stream", false)
                            .toString();
                } catch (Exception e) {
                    jsonPayload = String.format("{\"model\": \"qwen:4b\", \"prompt\": \"%s\", \"stream\": false}", prompt.replace("\"", "\\\"").replace("\n", "\\n"));
                }

                System.out.println("Sending to Ollama: " + jsonPayload);

                HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                        .uri(URI.create(baseUrl + "/api/generate"))
                        .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload));
                if (apiKey != null && !apiKey.trim().isEmpty()) {
                    reqBuilder.header("Authorization", "Bearer " + apiKey);
                }
                HttpRequest req = reqBuilder.build();
                HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());

                System.out.println("Ollama response: " + resp.body());

                if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                    JsonNode node = mapper.readTree(resp.body());
                    
                    // Check if response is complete
                    if (node.has("done") && node.get("done").asBoolean()) {
                        if (node.has("response")) {
                            return node.get("response").asText().trim();
                        } else if (node.has("text")) {
                            return node.get("text").asText().trim();
                        } else {
                            return "Received empty response from Ollama";
                        }
                    } else {
                        // Handle streaming response or incomplete response
                        if (node.has("response")) {
                            return node.get("response").asText().trim();
                        } else {
                            return "Response not complete yet";
                        }
                    }
                } else {
                    // If the error indicates the model was not found, try a set of fallbacks
                    if (resp.statusCode() == 404 && resp.body() != null && resp.body().toLowerCase().contains("model")) {
                        System.out.println("Ollama indicated model not found for '" + model + "' - attempting fallbacks");
                        List<String> fallbacks = Arrays.asList("qwen3:4b", "gemma3:1b");
                        for (String fb : fallbacks) {
                            if (fb.equalsIgnoreCase(model)) continue; // skip original
                            try {
                                String fbPayload = mapper.createObjectNode()
                                        .put("model", fb)
                                        .put("prompt", prompt)
                                        .put("stream", false)
                                        .toString();

                                System.out.println("Retrying with fallback model: " + fb);

                                HttpRequest.Builder fbBuilder = HttpRequest.newBuilder()
                                        .uri(URI.create(baseUrl + "/api/generate"))
                                        .header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString(fbPayload));
                                if (apiKey != null && !apiKey.trim().isEmpty()) {
                                    fbBuilder.header("Authorization", "Bearer " + apiKey);
                                }
                                HttpRequest fbReq = fbBuilder.build();
                                HttpResponse<String> fbResp = http.send(fbReq, HttpResponse.BodyHandlers.ofString());
                                System.out.println("Ollama fallback response(" + fb + "): " + fbResp.body());
                                if (fbResp.statusCode() >= 200 && fbResp.statusCode() < 300) {
                                    JsonNode fbNode = mapper.readTree(fbResp.body());
                                    if (fbNode.has("response")) {
                                        return fbNode.get("response").asText().trim();
                                    } else if (fbNode.has("text")) {
                                        return fbNode.get("text").asText().trim();
                                    }
                                }
                            } catch (IOException | InterruptedException inner) {
                                // continue to next fallback
                                System.out.println("Fallback model '" + fb + "' failed: " + inner.getMessage());
                            }
                        }
                    }
                    throw new RuntimeException("Ollama error: " + resp.statusCode() + " " + resp.body());
                }
            } catch (IOException | InterruptedException ex) {
                throw new RuntimeException("Failed to communicate with Ollama: " + ex.getMessage(), ex);
            }
        });
    }
}