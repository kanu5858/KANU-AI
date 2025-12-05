package com.lj.aichatapp.controllers;

import javafx.animation.FadeTransition;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.AnchorPane;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lj.aichatapp.models.Conversation;
import com.lj.aichatapp.models.Message;
import com.lj.aichatapp.models.MessageRole;
import com.lj.aichatapp.models.UserPreferences;
import com.lj.aichatapp.services.AIServiceManager;
import com.lj.aichatapp.utils.FxUtils;
import com.lj.aichatapp.utils.PreferencesManager;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.util.Duration;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.lang.reflect.Method;
import java.util.function.Consumer;

/**
 * MainController (extended for non-destructive streaming support)
 *
 * This file preserves all original behavior and adds:
 * - createEmptyAIBubble(), streamAIText(), finalizeAIMessage()
 * - sendWithStreaming(...) which attempts to use aiManager.sendStream(...) if available
 *   or falls back to aiManager.send(...) and simulates streaming.
 *
 * Drop-in replacement for your original MainController.java
 */
public class MainController {

    @FXML public VBox messagesBox;
    @FXML public ScrollPane scrollPane;
    @FXML public TextField inputField;
    @FXML public Button btnSend;
    @FXML public Label typingIndicator;
    @FXML public Button btnSettings;
    @FXML public Button btnClear;
    @FXML public ImageView logoView;

    // Ollama controls
    @FXML public ComboBox<String> modelComboBox;
    @FXML public TextField promptField;
    @FXML public TextArea responseArea;
    @FXML public Button sendButton;

    private Stage stage;
    private Conversation conversation;
    private UserPreferences prefs;
    private AIServiceManager aiManager;

    // Streaming helper: holds label for currently-streaming AI message
    private volatile Label currentStreamLabel = null;

    public void setStage(Stage stage) {
        this.stage = stage;
    }

    public void postInit() {
        prefs = PreferencesManager.loadPreferences();
        conversation = PreferencesManager.loadConversation(Conversation.class, new Conversation());
        aiManager = new AIServiceManager(prefs);

        conversation.getMessages().forEach(this::addMessageToView);

        scrollPane.vvalueProperty().bind(messagesBox.heightProperty());

        applyFontSettings();

        // Load logo
        try {
            InputStream is = getClass().getResourceAsStream("/images/kanu-logo.png");
            if (is == null) {
                Path p = Path.of(System.getProperty("user.dir"), "src", "main", "resources", "images", "kanu-logo.png");
                if (Files.exists(p)) is = Files.newInputStream(p);
            }
            if (is != null && logoView != null)
                logoView.setImage(new Image(is));

        } catch (Exception e) {
            System.out.println("logo not found: " + e.getMessage());
        }

        fetchModelsFromOllama();
    }

    // ---------------------------------------------------------
    // SEND MESSAGE
    // ---------------------------------------------------------
    @FXML
    public void onSendMessage() {
        String text = inputField.getText();
        if (text == null || text.isBlank()) return;
        inputField.clear();

        Message userMsg = new Message(MessageRole.USER, text);
        conversation.addMessage(userMsg);
        addMessageToView(userMsg);
        PreferencesManager.saveConversation(conversation);

        setTyping(true);

        // Use streaming-aware wrapper: tries real streaming, otherwise simulates
        sendWithStreaming(conversation.getMessages(), prefs.getModel(),
                chunk -> {
                    // called for each chunk (word/partial)
                    if (currentStreamLabel == null) {
                        currentStreamLabel = createEmptyAIBubble();
                    }
                    streamAIText(currentStreamLabel, chunk);
                },
                () -> {
                    // called when streaming completes
                    if (currentStreamLabel != null) {
                        finalizeAIMessage(currentStreamLabel);
                        currentStreamLabel = null;
                    }
                    Platform.runLater(() -> setTyping(false));
                }
        );
    }

    // ---------------------------------------------------------
    // Send with streaming (tries aiManager.sendStream, falls back to send)
    // ---------------------------------------------------------
    private CompletableFuture<String> sendWithStreaming(List<Message> messages,
                                                        String model,
                                                        Consumer<String> onChunk,
                                                        Runnable onComplete) {
        // 1) Try to call aiManager.sendStream(List<Message>, String, Consumer<String>, Runnable)
        try {
            Method m = aiManager.getClass().getMethod("sendStream", List.class, String.class, Consumer.class, Runnable.class);
            Object res = m.invoke(aiManager, messages, model, onChunk, onComplete);
            if (res instanceof CompletableFuture) {
                @SuppressWarnings("unchecked")
                CompletableFuture<String> cf = (CompletableFuture<String>) res;
                // Ensure completion handlers: if method didn't call onComplete, attach here
                cf.whenComplete((s, e) -> {
                    if (e != null) {
                        Platform.runLater(() -> showError("AI Error: " + e.getMessage()));
                    }
                    // attempt to finish if not already finished
                    onComplete.run();
                });
                return cf;
            }
        } catch (NoSuchMethodException ns) {
            // expected if AIServiceManager doesn't support streaming - we'll fallback
        } catch (Exception ex) {
            // If reflection invocation failed, show error and fallback to non-streaming path
            Platform.runLater(() -> showError("Streaming init failed: " + ex.getMessage()));
        }

        // 2) Fallback: call existing aiManager.send(...) and simulate streaming
        CompletableFuture<String> full = aiManager.send(messages, model);
        full.thenAcceptAsync(fullResp -> {
            // If streaming wasn't used, simulate streaming by splitting into tokens (words)
            // Stream words with a small delay in a background thread
            String[] parts = fullResp.split("(?<=\\s)|(?=\\s)"); // keep spaces so spacing preserved
            CompletableFuture.runAsync(() -> {
                try {
                    for (String part : parts) {
                        onChunk.accept(part);
                        try { Thread.sleep(25); } catch (InterruptedException ignored) {}
                    }
                } finally {
                    onComplete.run();
                }
            });
        }).exceptionally(e -> {
            Platform.runLater(() -> {
                setTyping(false);
                showError("AI Error: " + e.getMessage());
            });
            return null;
        });

        return full;
    }

    // ---------------------------------------------------------
    // OLLAMA SEND
    // ---------------------------------------------------------
    @FXML
    public void sendPrompt() {
        String prompt = promptField != null ? promptField.getText() : null;
        if (prompt == null || prompt.isBlank()) return;

        String selectedModel = (modelComboBox != null && modelComboBox.getValue() != null)
                ? modelComboBox.getValue()
                : prefs.getModel();

        setTyping(true);
        if (sendButton != null) sendButton.setDisable(true);
        if (responseArea != null) responseArea.setText("Waiting for response...");

        String ollamaUrl = prefs.getOllamaHost() + "/api/generate";

        String jsonPayload;
        try {
            ObjectMapper mapper = new ObjectMapper();
            JsonNode payload = mapper.createObjectNode()
                    .put("model", selectedModel)
                    .put("prompt", prompt)
                    .put("stream", false);
            jsonPayload = mapper.writeValueAsString(payload);
        } catch (Exception e) {
            jsonPayload = "{\"model\":\"" + selectedModel + "\",\"prompt\":\"" +
                    prompt.replace("\"", "\\\"") + "\",\"stream\":false}";
        }

        HttpClient http = HttpClient.newHttpClient();
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                .uri(URI.create(ollamaUrl))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonPayload));

        String apiKey = prefs.getProviderKeys().getOrDefault("ollama", "");
        if (!apiKey.isBlank())
            reqBuilder.header("Authorization", "Bearer " + apiKey);

        CompletableFuture.supplyAsync(() -> {
            try {
                HttpResponse<String> resp = http.send(reqBuilder.build(),
                        HttpResponse.BodyHandlers.ofString());

                if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                    ObjectMapper mapper = new ObjectMapper();
                    JsonNode node = mapper.readTree(resp.body());
                    return node.has("response") ?
                            node.get("response").asText() :
                            node.has("text") ? node.get("text").asText() : resp.body();
                }
                return "Ollama error: " + resp.statusCode();
            } catch (Exception e) {
                return "Error: " + e.getMessage();
            }
        }).thenAcceptAsync(result -> {
            Platform.runLater(() -> {
                setTyping(false);
                if (sendButton != null) sendButton.setDisable(false);
                responseArea.setText(result);
                if (promptField != null) promptField.clear();
            });
        }, Platform::runLater);
    }

    // ---------------------------------------------------------
    // MODEL LOADING
    // ---------------------------------------------------------
    private void fetchModelsFromOllama() {
        if (modelComboBox == null) return;

        String tagsUrl = prefs.getOllamaHost() + "/api/tags";
        HttpClient http = HttpClient.newHttpClient();

        HttpRequest.Builder rb = HttpRequest.newBuilder()
                .uri(URI.create(tagsUrl))
                .GET();

        String apiKey = prefs.getProviderKeys().getOrDefault("ollama", "");
        if (!apiKey.isBlank())
            rb.header("Authorization", "Bearer " + apiKey);

        CompletableFuture.supplyAsync(() -> {
            try {
                HttpResponse<String> response =
                        http.send(rb.build(), HttpResponse.BodyHandlers.ofString());

                ObjectMapper mapper = new ObjectMapper();
                JsonNode root = mapper.readTree(response.body());
                JsonNode models = root.has("models") ? root.get("models") : root;

                List<String> names = new ArrayList<>();
                if (models.isArray()) {
                    for (JsonNode m : models) {
                        if (m.has("name")) names.add(m.get("name").asText());
                        else if (m.isTextual()) names.add(m.asText());
                    }
                }
                if (names.isEmpty())
                    names = List.of("qwen:4b", "qwen3:4b", "gemma3:1b");

                return names;
            } catch (Exception e) {
                return List.of("qwen:4b", "qwen3:4b", "gemma3:1b");
            }
        }).thenAcceptAsync(models -> {
            Platform.runLater(() -> {
                modelComboBox.setItems(FXCollections.observableArrayList(models));
                String pref = prefs.getModel();
                if (models.contains(pref))
                    modelComboBox.setValue(pref);
                else
                    modelComboBox.getSelectionModel().selectFirst();
            });
        }, Platform::runLater);
    }

    private void setTyping(boolean on) {
        Platform.runLater(() -> typingIndicator.setText(on ? "AI is typing..." : ""));
    }

    // ---------------------------------------------------------
    // CHATGPT-STYLE BUBBLES (NEW)
    // ---------------------------------------------------------
    private HBox createUserMessage(String text) {
        Label lbl = new Label(text);
        lbl.setWrapText(true);
        lbl.getStyleClass().addAll("message-bubble", "message-user");

        HBox box = new HBox(lbl);
        box.setAlignment(Pos.CENTER_RIGHT);
        return box;
    }

    private HBox createAIMessage(String text) {
        Label lbl = new Label(text);
        lbl.setWrapText(true);
        lbl.getStyleClass().addAll("message-bubble", "message-ai");

        HBox box = new HBox(lbl);
        box.setAlignment(Pos.CENTER_LEFT);
        return box;
    }

    @SuppressWarnings("unchecked")
    public void addMessageToView(Message m) {
        HBox wrapper;

        if (m.getRole() == MessageRole.USER)
            wrapper = createUserMessage(m.getContent());
        else
            wrapper = createAIMessage(m.getContent());

        messagesBox.getChildren().add(wrapper);
        playFadeIn(wrapper);
    }

    // ---------------------------------------------------------
    // Streaming helpers (ADDITIONS)
    // ---------------------------------------------------------
    /**
     * Create an empty AI message bubble and add it to the view.
     * Returns the Label that will receive streaming text.
     */
    private Label createEmptyAIBubble() {
        Label lbl = new Label("");
        lbl.setWrapText(true);
        lbl.getStyleClass().addAll("message-bubble", "message-ai");

        HBox box = new HBox(lbl);
        box.setAlignment(Pos.CENTER_LEFT);

        Platform.runLater(() -> {
            messagesBox.getChildren().add(box);
            playFadeIn(box);
        });

        return lbl;
    }

    /**
     * Append chunk of text to the streaming label on the JavaFX thread.
     */
    private void streamAIText(Label label, String chunk) {
        Platform.runLater(() -> {
            if (label != null) {
                label.setText(label.getText() + chunk);
            }
        });
    }

    /**
     * Finalize the streamed AI message by adding it to the conversation and saving.
     */
    private void finalizeAIMessage(Label label) {
        if (label == null) return;
        String text = label.getText();
        Message aiMsg = new Message(MessageRole.ASSISTANT, text);
        conversation.addMessage(aiMsg);
        PreferencesManager.saveConversation(conversation);
    }

    // ---------------------------------------------------------
    // ANIMATION
    // ---------------------------------------------------------
    private void playFadeIn(Node node) {
        FadeTransition ft = new FadeTransition(Duration.millis(250), node);
        ft.setFromValue(0);
        ft.setToValue(1);
        ft.play();
    }

    // ---------------------------------------------------------
    // SETTINGS / CLEAR / COPY / THEME
    // ---------------------------------------------------------
    @FXML
    public void onOpenSettings() {
        try {
            java.net.URL url = getClass().getResource("/views/settings.fxml");
            if (url == null) {
                showError("Settings file missing!");
                return;
            }

            FXMLLoader loader = new FXMLLoader(url);
            AnchorPane pane = loader.load();

            SettingsController ctrl = loader.getController();
            ctrl.initWithPreferences(prefs);

            Stage s = new Stage();
            s.setTitle("Settings");
            s.initModality(Modality.APPLICATION_MODAL);
            s.initOwner(stage);
            s.setScene(new Scene(pane, 500, 450));
            s.showAndWait();

            prefs = PreferencesManager.loadPreferences();
            aiManager = new AIServiceManager(prefs);
            applyFontSettings();
            applyTheme();

        } catch (Exception e) {
            showError("Settings error: " + e.getMessage());
        }
    }

    @FXML
    public void onClearConversation() {
        conversation.clear();
        messagesBox.getChildren().clear();
        PreferencesManager.saveConversation(conversation);
    }

    @FXML
    public void onCopyLast() {
        if (conversation.getMessages().isEmpty()) return;

        Message last = conversation.getMessages()
                .get(conversation.getMessages().size() - 1);

        ClipboardContent content = new ClipboardContent();
        content.putString(last.getContent());
        Clipboard.getSystemClipboard().setContent(content);
    }

    private void showError(String text) {
        Alert a = new Alert(Alert.AlertType.ERROR, text, ButtonType.OK);
        a.initOwner(stage);
        a.showAndWait();
    }

    private void applyTheme() {
        if ("dark".equalsIgnoreCase(prefs.getTheme())) {
            if (!stage.getScene().getRoot().getStyleClass().contains("dark"))
                stage.getScene().getRoot().getStyleClass().add("dark");
        } else {
            stage.getScene().getRoot().getStyleClass().remove("dark");
        }

        stage.getScene().getStylesheets().clear();
        stage.getScene().getStylesheets()
                .add(getClass().getResource("/css/theme.css").toExternalForm());
    }

    private void applyFontSettings() {
        if (stage == null || stage.getScene() == null || prefs == null) return;

        int px = switch (prefs.getFontSize().toLowerCase()) {
            case "small" -> 12;
            case "large" -> 16;
            default -> 14;
        };

        String family = prefs.getFontFamily() != null ?
                prefs.getFontFamily() : "System";

        stage.getScene().getRoot()
                .setStyle(String.format("-fx-font-size:%dpx; -fx-font-family:'%s';", px, family));
    }

}
