package com.studysync.presentation.ui.components;

import com.studysync.domain.entity.StudyGoal;
import com.studysync.domain.entity.StudySession;
import com.studysync.domain.entity.Task;
import com.studysync.presentation.ui.AppNavigator;
import com.studysync.presentation.ui.ModalManager;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Compact single-view Session Details modal shared between {@link StudyPlannerPanel}
 * and {@link CalendarViewPanel}. Displays timing, focus, points, linked task/goal
 * (deep-linked to Tasks via {@link AppNavigator}), live session notes ({@code sessionText}),
 * and end-of-session summary ({@code notes}).
 */
public final class SessionDetailsModal {

    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy");
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");

    private SessionDetailsModal() { }

    public static void show(StudySession session,
                            Map<String, StudyGoal> goalsById,
                            Map<String, Task> tasksById,
                            AppNavigator appNavigator,
                            ModalManager modalManager,
                            Consumer<Node> fallbackShowModal,
                            Runnable fallbackCloseModal) {
        if (session == null) {
            return;
        }
        Runnable dismiss = () -> {
            if (modalManager != null) {
                modalManager.closeTop();
            } else if (fallbackCloseModal != null) {
                fallbackCloseModal.run();
            }
        };

        VBox card = new VBox(14);
        card.setPadding(new Insets(20));
        card.getStyleClass().add("modal-card");
        card.setMaxWidth(560);
        card.setMaxHeight(Region.USE_PREF_SIZE);

        // Compact banner header
        VBox header = new VBox(8);
        header.getStyleClass().add("session-details-header");

        Label title = new Label("Study Session");
        Label icon = TaskStyleUtils.iconLabel("\u270E", 18);
        TaskStyleUtils.textColor(icon, "#ffffff");
        title.setGraphic(icon);
        TaskStyleUtils.fontBold(title, 18);
        TaskStyleUtils.textColor(title, "#ffffff");

        String startStr = session.getStartTime() != null ? session.getStartTime().format(TIME_FORMAT) : "N/A";
        String endStr = session.getEndTime() != null ? session.getEndTime().format(TIME_FORMAT) : "In progress";
        Label dateTime = new Label(session.getDate().format(DATE_FORMAT) + " \u00B7 " + startStr + " \u2013 " + endStr);
        dateTime.setWrapText(true);
        TaskStyleUtils.fontNormal(dateTime, 13);
        TaskStyleUtils.textColor(dateTime, "#f1f5f9");

        int focus = Math.max(0, Math.min(5, session.getFocusLevel()));
        String focusText = focus > 0
                ? "\u2605".repeat(focus) + "\u2606".repeat(5 - focus) + " (" + focus + "/5)"
                : "Not rated";

        FlowPane metrics = new FlowPane(18, 8,
                metricChip("Duration", session.getDurationMinutes() + " min"),
                metricChip("Focus", focusText),
                metricChip("Points", session.getPointsEarned() + " pts"));
        header.getChildren().addAll(title, dateTime, metrics);
        card.getChildren().add(header);

        // Linked task / goal metadata
        StudyGoal linkedGoal = resolveGoal(session, goalsById);
        String resolvedTaskId = session.getTaskId() != null && !session.getTaskId().isBlank()
                ? session.getTaskId()
                : (linkedGoal != null ? linkedGoal.getTaskId() : null);
        Task linkedTask = resolveTask(resolvedTaskId, tasksById);

        if (linkedTask != null || linkedGoal != null) {
            VBox linkBox = new VBox(4);
            linkBox.getStyleClass().add("modal-section");
            if (linkedTask != null) {
                String taskLabel = formatTaskTitle(linkedTask, tasksById);
                if (appNavigator != null && appNavigator != AppNavigator.noOp()) {
                    Hyperlink taskLink = new Hyperlink("Task: " + taskLabel);
                    taskLink.setWrapText(true);
                    taskLink.setPadding(Insets.EMPTY);
                    TaskStyleUtils.fontSemiBold(taskLink, 13);
                    taskLink.setOnAction(e -> {
                        dismiss.run();
                        appNavigator.openTask(linkedTask.getId());
                    });
                    linkBox.getChildren().add(taskLink);
                } else {
                    Label taskLbl = new Label("Task: " + taskLabel);
                    taskLbl.setWrapText(true);
                    TaskStyleUtils.fontSemiBold(taskLbl, 13);
                    TaskStyleUtils.textColor(taskLbl, TaskStyleUtils.COLOR_PRIMARY);
                    linkBox.getChildren().add(taskLbl);
                }
            }
            if (linkedGoal != null && linkedGoal.getDescription() != null && !linkedGoal.getDescription().isBlank()) {
                Label goalLbl = new Label("Goal: " + linkedGoal.getDescription());
                goalLbl.setWrapText(true);
                TaskStyleUtils.fontNormal(goalLbl, 12);
                TaskStyleUtils.textColor(goalLbl, TaskStyleUtils.COLOR_PURPLE);
                linkBox.getChildren().add(goalLbl);
            }
            card.getChildren().add(linkBox);
        }

        // Live session notes (sessionText)
        String liveText = session.getSessionText();
        String summaryNotes = session.getNotes();
        boolean hasLiveText = liveText != null && !liveText.isBlank();
        boolean hasSummary = summaryNotes != null && !summaryNotes.isBlank();

        if (hasLiveText) {
            card.getChildren().add(readOnlyNotesSection("Live Session Notes", liveText, 6));
        }
        if (hasSummary) {
            card.getChildren().add(readOnlyNotesSection("End-of-Session Summary", summaryNotes, 4));
        }
        if (!hasLiveText && !hasSummary) {
            Label empty = new Label("No live notes or end-of-session summary recorded.");
            empty.setWrapText(true);
            TaskStyleUtils.fontItalic(empty, 12);
            TaskStyleUtils.textColor(empty, TaskStyleUtils.COLOR_MUTED);
            card.getChildren().add(empty);
        }

        Button closeButton = new Button("Close");
        closeButton.getStyleClass().addAll("btn-primary", "btn-modal");
        closeButton.setDefaultButton(true);
        closeButton.setOnAction(e -> dismiss.run());
        HBox buttons = new HBox(closeButton);
        buttons.setAlignment(Pos.CENTER_RIGHT);
        card.getChildren().add(buttons);

        ScrollPane scroll = new ScrollPane(card);
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("transparent-bg");
        scroll.setMaxWidth(580);
        scroll.setMaxHeight(620);

        if (modalManager != null) {
            modalManager.show(scroll, closeButton, modalManager::closeTop, true);
        } else if (fallbackShowModal != null) {
            fallbackShowModal.accept(scroll);
        }
    }

    private static VBox metricChip(String label, String value) {
        VBox box = new VBox(2);
        Label val = new Label(value);
        TaskStyleUtils.fontBold(val, 14);
        TaskStyleUtils.textColor(val, "#ffffff");
        Label lbl = new Label(label);
        TaskStyleUtils.fontNormal(lbl, 11);
        TaskStyleUtils.textColor(lbl, "#e2e8f0");
        box.getChildren().addAll(val, lbl);
        return box;
    }

    private static VBox readOnlyNotesSection(String heading, String text, int maxRows) {
        VBox box = new VBox(6);
        Label title = new Label(heading);
        TaskStyleUtils.fontBold(title, 13);
        TextArea area = new TextArea(text);
        area.setEditable(false);
        area.setWrapText(true);
        area.setPrefRowCount(Math.min(maxRows, Math.max(2, text.split("\\R", -1).length + 1)));
        area.setAccessibleText(heading);
        box.getChildren().addAll(title, area);
        return box;
    }

    private static StudyGoal resolveGoal(StudySession session, Map<String, StudyGoal> goalsById) {
        if (session.getGoalId() == null || session.getGoalId().isBlank()) {
            return null;
        }
        if (goalsById != null && goalsById.containsKey(session.getGoalId())) {
            return goalsById.get(session.getGoalId());
        }
        try {
            return StudyGoal.findById(session.getGoalId()).orElse(null);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Task resolveTask(String taskId, Map<String, Task> tasksById) {
        if (taskId == null || taskId.isBlank()) {
            return null;
        }
        if (tasksById != null && tasksById.containsKey(taskId)) {
            return tasksById.get(taskId);
        }
        try {
            return Task.findById(taskId).orElse(null);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String formatTaskTitle(Task task, Map<String, Task> tasksById) {
        if (task.getParentId() != null) {
            Task parent = resolveTask(task.getParentId(), tasksById);
            if (parent != null && parent.getTitle() != null && !parent.getTitle().isBlank()) {
                return parent.getTitle() + " / " + task.getTitle();
            }
        }
        return task.getTitle();
    }
}
