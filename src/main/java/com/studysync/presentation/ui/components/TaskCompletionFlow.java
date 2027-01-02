package com.studysync.presentation.ui.components;

import com.studysync.domain.entity.StudyGoal;
import com.studysync.domain.entity.Task;
import com.studysync.domain.service.DateTimeService;
import com.studysync.domain.service.StudyService;
import com.studysync.domain.service.TaskService;
import com.studysync.domain.service.TaskUpdate;
import com.studysync.presentation.ui.ModalManager;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Shared task-completion confirmation flow used by both {@link StudyPlannerPanel}
 * and {@link TaskManagementPanel} (for quick Done and task-form status completion).
 *
 * <p>A plain task with nothing pending completes immediately; otherwise a modal explains
 * subtasks, recurrence, auto-completed parent, and pending goals, handles midnight rollover
 * cleanly by re-previewing, and commits in one {@link StudyService} transaction.</p>
 */
public final class TaskCompletionFlow {

    private static final DateTimeFormatter SHORT_DAY = DateTimeFormatter.ofPattern("EEE, MMM d");

    private final StudyService studyService;
    private final TaskService taskService;
    private final DateTimeService dateTimeService;
    private final ModalManager modalManager;
    private final Consumer<Node> fallbackShowModal;
    private final Runnable fallbackCloseModal;

    public TaskCompletionFlow(StudyService studyService,
                              TaskService taskService,
                              DateTimeService dateTimeService,
                              ModalManager modalManager,
                              Consumer<Node> fallbackShowModal,
                              Runnable fallbackCloseModal) {
        this.studyService = Objects.requireNonNull(studyService, "studyService");
        this.taskService = Objects.requireNonNull(taskService, "taskService");
        this.dateTimeService = Objects.requireNonNull(dateTimeService, "dateTimeService");
        this.modalManager = modalManager;
        this.fallbackShowModal = fallbackShowModal;
        this.fallbackCloseModal = fallbackCloseModal;
    }

    /** Completes a task directly, prompting if subtasks, recurrence, parent auto-completion, or pending goals exist. */
    public void completeTask(Task task, String displayTitle, Map<String, Task> tasksById,
                             Runnable onCompleted, Consumer<String> onError) {
        startCompletion(task, displayTitle, null, tasksById, null, onCompleted, onError);
    }

    /**
     * Applies field edits from a task form and completes the task atomically in one transaction,
     * running the same pending-goal / subtask / recurrence confirmation beforehand.
     */
    public void updateAndCompleteTask(Task task, String displayTitle, TaskUpdate updateWithoutCompletion,
                                      Map<String, Task> tasksById, Runnable onCompleted, Consumer<String> onError) {
        startCompletion(task, displayTitle, updateWithoutCompletion, tasksById, null, onCompleted, onError);
    }

    private void startCompletion(Task task, String displayTitle, TaskUpdate updateWithoutCompletion,
                                 Map<String, Task> tasksById, String notice,
                                 Runnable onCompleted, Consumer<String> onError) {
        TaskService.CompletionPreview subtasks;
        StudyService.PendingTaskGoals pending;
        try {
            subtasks = taskService.previewTaskCompletion(task);
            pending = studyService.previewPendingGoalsForCompletion(task);
        } catch (Exception ex) {
            if (onError != null) {
                onError.accept("Could not complete task: " + ex.getMessage());
            }
            return;
        }
        boolean needsConfirmation = notice != null
                || subtasks.unfinishedSubtasks() > 0
                || !pending.isEmpty()
                || task.isRecurring()
                || pending.completedParent() != null;
        if (!needsConfirmation) {
            try {
                executeCompletion(task, updateWithoutCompletion, pending, StudyService.PendingGoalChoice.LEAVE);
            } catch (Exception ex) {
                if (onError != null) {
                    onError.accept("Could not complete task: " + ex.getMessage());
                }
                return;
            }
            if (onCompleted != null) {
                onCompleted.run();
            }
            return;
        }
        showDialog(task, displayTitle, updateWithoutCompletion, subtasks, pending, tasksById, notice, onCompleted, onError);
    }

    private void executeCompletion(Task task, TaskUpdate updateWithoutCompletion,
                                   StudyService.PendingTaskGoals pending,
                                   StudyService.PendingGoalChoice choice) {
        if (updateWithoutCompletion != null) {
            studyService.updateAndCompleteTask(task, updateWithoutCompletion, pending, choice);
        } else {
            studyService.completeTask(task, pending, choice);
        }
    }

    private void showDialog(Task task, String displayTitle, TaskUpdate updateWithoutCompletion,
                            TaskService.CompletionPreview subtasks, StudyService.PendingTaskGoals pending,
                            Map<String, Task> tasksById, String notice, Runnable onCompleted,
                            Consumer<String> onError) {
        VBox content = new VBox(12);
        content.setPadding(new Insets(20));
        content.getStyleClass().add("modal-content");
        content.setMaxWidth(480);
        content.setMaxHeight(Region.USE_PREF_SIZE);

        Label header = new Label("Complete \u201C" + displayTitle + "\u201D?");
        header.setWrapText(true);
        TaskStyleUtils.fontBold(header, 16);
        content.getChildren().add(header);

        if (notice != null) {
            Label reloaded = new Label(notice);
            reloaded.setWrapText(true);
            TaskStyleUtils.fontNormal(reloaded, 12);
            TaskStyleUtils.textColor(reloaded, TaskStyleUtils.DUE_TODAY_COLOR);
            content.getChildren().add(reloaded);
        }

        if (subtasks.unfinishedSubtasks() > 0) {
            String text = "This also completes " + count(subtasks.unfinishedSubtasks(), "unfinished subtask");
            if (subtasks.recurringSubtasks() > 0) {
                text += "; " + subtasks.recurringSubtasks() + " of them "
                        + (subtasks.recurringSubtasks() == 1 ? "is" : "are") + " recurring and will stop repeating";
            }
            content.getChildren().add(mutedLabel(text + "."));
        }
        if (task.isRecurring()) {
            content.getChildren().add(mutedLabel("It repeats: completing it ends all its future occurrences."));
        }
        Task parent = pending.completedParent();
        if (parent != null) {
            content.getChildren().add(mutedLabel("This also completes its parent \u201C" + parent.getTitle()
                    + "\u201D, as its last unfinished subtask."));
        }

        ToggleGroup choices = new ToggleGroup();
        if (!pending.isEmpty()) {
            List<StudyGoal> goals = Stream.concat(pending.today().stream(), pending.later().stream()).toList();
            Label intro = new Label(count(goals.size(), "goal") + " still pending:");
            TaskStyleUtils.fontSemiBold(intro, 13);
            VBox list = new VBox(2);
            goals.forEach(goal -> list.getChildren().add(mutedLabel("\u2022 " + goal.getDescription()
                    + otherTaskSuffix(goal, task, parent, tasksById) + " \u00B7 "
                    + (goal.getDate().equals(pending.date()) ? "today"
                    : goal.getDate().format(SHORT_DAY)))));
            VBox options = new VBox(6);
            if (!pending.today().isEmpty()) {
                options.getChildren().add(choice(choices, StudyService.PendingGoalChoice.MARK_TODAY_DONE,
                        pending.later().isEmpty() ? "Mark them done"
                                : "Mark today's goals done and drop the later ones"));
            }
            options.getChildren().addAll(
                    choice(choices, StudyService.PendingGoalChoice.DROP,
                            (goals.size() == 1 ? "Drop it" : "Drop them") + " (no credit, no penalty)"),
                    choice(choices, StudyService.PendingGoalChoice.LEAVE,
                            "Leave " + (goals.size() == 1 ? "it" : "them") + " pending (missed if not done)"));
            choices.selectToggle(choices.getToggles().getFirst());
            content.getChildren().addAll(intro, list, options);
        }

        Label error = new Label();
        error.setWrapText(true);
        TaskStyleUtils.textColor(error, TaskStyleUtils.COLOR_DANGER);
        error.setVisible(false);
        error.setManaged(false);

        Button cancel = new Button("Cancel");
        cancel.getStyleClass().addAll("btn-cancel", "btn-modal");
        cancel.setOnAction(event -> dismissModal());

        Button complete = new Button("Complete task");
        complete.getStyleClass().addAll("btn-success", "btn-modal");
        complete.setDefaultButton(true);
        complete.setOnAction(event -> {
            StudyService.PendingGoalChoice selected = choices.getSelectedToggle() == null
                    ? StudyService.PendingGoalChoice.LEAVE
                    : (StudyService.PendingGoalChoice) choices.getSelectedToggle().getUserData();
            try {
                executeCompletion(task, updateWithoutCompletion, pending, selected);
            } catch (Exception ex) {
                if (!pending.date().equals(dateTimeService.getCurrentDate())) {
                    // Replace the stale confirmation modal with fresh today/later choices.
                    dismissModal();
                    startCompletion(task, displayTitle, updateWithoutCompletion, tasksById,
                            ex.getMessage(), onCompleted, onError);
                    return;
                }
                error.setText("Could not complete task: " + ex.getMessage());
                error.setVisible(true);
                error.setManaged(true);
                return;
            }
            dismissModal();
            if (onCompleted != null) {
                onCompleted.run();
            }
        });

        HBox buttons = new HBox(10, cancel, complete);
        buttons.setAlignment(Pos.CENTER_RIGHT);
        content.getChildren().addAll(error, buttons);

        ScrollPane wrapper = new ScrollPane(content);
        wrapper.setFitToWidth(true);
        wrapper.getStyleClass().add("transparent-bg");
        wrapper.setMaxWidth(500);
        wrapper.setMaxHeight(600);

        if (modalManager != null) {
            modalManager.show(wrapper, complete, modalManager::closeTop, false);
        } else if (fallbackShowModal != null) {
            fallbackShowModal.accept(wrapper);
        }
    }

    private void dismissModal() {
        if (modalManager != null) {
            modalManager.closeTop();
        } else if (fallbackCloseModal != null) {
            fallbackCloseModal.run();
        }
    }

    private static RadioButton choice(ToggleGroup group, StudyService.PendingGoalChoice value, String label) {
        RadioButton option = new RadioButton(label);
        option.setToggleGroup(group);
        option.setUserData(value);
        option.setWrapText(true);
        return option;
    }

    private static Label mutedLabel(String text) {
        Label label = new Label(text);
        label.setWrapText(true);
        TaskStyleUtils.fontNormal(label, 12);
        TaskStyleUtils.textColor(label, TaskStyleUtils.COLOR_MUTED);
        return label;
    }

    private static String count(int n, String noun) {
        return n + " " + noun + (n == 1 ? "" : "s");
    }

    private static String otherTaskSuffix(StudyGoal goal, Task task, Task parent, Map<String, Task> tasksById) {
        if (task.getId().equals(goal.getTaskId())) {
            return "";
        }
        Task owner = parent != null && parent.getId().equals(goal.getTaskId())
                ? parent : (tasksById != null ? tasksById.get(goal.getTaskId()) : null);
        if (owner == null && goal.getTaskId() != null) {
            owner = Task.findById(goal.getTaskId()).orElse(null);
        }
        return owner == null ? "" : " (" + owner.getTitle() + ")";
    }
}
