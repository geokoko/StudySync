package com.studysync.presentation.ui.components;

import com.studysync.domain.entity.DailyReflection;
import com.studysync.domain.service.StudyService;
import javafx.animation.PauseTransition;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.util.Duration;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

/**
 * Shared autosaving daily reflection editor used by both {@link ReflectionDiaryPanel}
 * and {@link StudyPlannerPanel}. Handles debounced autosave (1.5s), {@code Ctrl+S},
 * focus-loss flush, dirty tracking, and inline save/error status without blocking modals.
 */
public final class ReflectionEditor {

    private static final DateTimeFormatter SAVED_AT_FORMAT = DateTimeFormatter.ofPattern("HH:mm");

    private final StudyService studyService;
    private final Runnable onSaved;
    private final TextArea textArea = new TextArea();
    private final Label wordCountLabel = new Label();
    private final Label statusLabel = new Label();
    private final PauseTransition autosave = new PauseTransition(Duration.seconds(1.5));

    private LocalDate openDate;
    private String savedText = "";
    private boolean populating;

    public ReflectionEditor(StudyService studyService, Runnable onSaved) {
        this.studyService = Objects.requireNonNull(studyService, "studyService");
        this.onSaved = onSaved;

        textArea.setWrapText(true);
        textArea.getStyleClass().add("diary-editor");
        textArea.setAccessibleText("Daily reflection");

        TaskStyleUtils.fontNormal(wordCountLabel, 11);
        TaskStyleUtils.textColor(wordCountLabel, TaskStyleUtils.COLOR_MUTED);
        TaskStyleUtils.fontNormal(statusLabel, 11);

        autosave.setOnFinished(e -> flush());

        textArea.textProperty().addListener((obs, oldText, newText) -> {
            updateWordCount(newText);
            if (populating) {
                return;
            }
            if (normalize(newText).equals(savedText)) {
                autosave.stop();
                statusLabel.setText("");
                return;
            }
            report("Unsaved\u2026", TaskStyleUtils.COLOR_ORANGE);
            autosave.playFromStart();
        });
        textArea.focusedProperty().addListener((obs, wasFocused, focused) -> {
            if (!focused) {
                flush();
            }
        });
        textArea.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (new KeyCodeCombination(KeyCode.S, KeyCombination.SHORTCUT_DOWN).match(event)) {
                flush();
                event.consume();
            }
        });
    }

    public TextArea getTextArea() {
        return textArea;
    }

    public Label getWordCountLabel() {
        return wordCountLabel;
    }

    public Label getStatusLabel() {
        return statusLabel;
    }

    public LocalDate getOpenDate() {
        return openDate;
    }

    public boolean isDirty() {
        return !normalize(textArea.getText()).equals(savedText);
    }

    void setAutosaveDelay(Duration duration) {
        autosave.setDuration(duration);
    }

    /**
     * Flushes any unsaved edit for the currently open date, then loads {@code date} from the service.
     *
     * @return {@code false} if flushing failed so the caller can keep the current date open
     */
    public boolean openDate(LocalDate date) {
        if (!flush()) {
            return false;
        }
        String loaded = studyService.getDailyReflectionForDate(date)
                .map(DailyReflection::getReflectionText)
                .orElse("");
        loadContent(date, loaded);
        return true;
    }

    /**
     * Populates the editor with already-loaded text for {@code date} without triggering autosave.
     */
    public void loadContent(LocalDate date, String text) {
        autosave.stop();
        openDate = date;
        savedText = normalize(text);
        populating = true;
        textArea.setText(savedText);
        populating = false;
        updateWordCount(savedText);
        statusLabel.setText("");
    }

    /**
     * Persists the editor text when it differs from what is stored.
     *
     * @return {@code false} when saving failed so unsaved text stays intact on screen
     */
    public boolean flush() {
        autosave.stop();
        if (openDate == null) {
            return true;
        }
        String text = normalize(textArea.getText());
        if (text.equals(savedText)) {
            return true;
        }
        try {
            studyService.saveReflectionText(openDate, text);
            savedText = text;
            report(text.isBlank() ? "Entry deleted" : "Saved " + LocalTime.now().format(SAVED_AT_FORMAT),
                    TaskStyleUtils.COLOR_SUCCESS);
            if (onSaved != null) {
                onSaved.run();
            }
            return true;
        } catch (Exception ex) {
            report("Not saved, text kept here: " + ex.getMessage(), TaskStyleUtils.COLOR_DANGER);
            return false;
        }
    }

    public void report(String message, String color) {
        statusLabel.setText(message);
        TaskStyleUtils.textColor(statusLabel, color);
    }

    private void updateWordCount(String text) {
        String trimmed = text == null ? "" : text.trim();
        int words = trimmed.isEmpty() ? 0 : trimmed.split("\\s+").length;
        wordCountLabel.setText(words == 1 ? "1 word" : words + " words");
    }

    private static String normalize(String text) {
        return text == null ? "" : text;
    }
}
