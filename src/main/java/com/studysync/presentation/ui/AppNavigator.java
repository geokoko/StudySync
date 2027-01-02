package com.studysync.presentation.ui;

import java.time.LocalDate;
import java.util.function.Consumer;

/**
 * Cross-tab navigation and live-refresh coordinator owned by {@link StudySyncUI}.
 * Panels and the singleton Profile window use this to deep-link across workspaces
 * and trigger live Profile refreshes after data mutations without holding direct
 * references to sibling panels.
 */
public final class AppNavigator {

    private static final AppNavigator NO_OP = new AppNavigator(null, null, null, null, null);

    private final Consumer<String> onOpenTask;
    private final Consumer<LocalDate> onOpenPlannerDate;
    private final Consumer<LocalDate> onOpenDiaryDate;
    private final Runnable onDataChanged;
    private final Consumer<String> onSessionDeleted;

    public AppNavigator(Consumer<String> onOpenTask,
                        Consumer<LocalDate> onOpenPlannerDate,
                        Consumer<LocalDate> onOpenDiaryDate,
                        Runnable onDataChanged) {
        this(onOpenTask, onOpenPlannerDate, onOpenDiaryDate, onDataChanged, null);
    }

    public AppNavigator(Consumer<String> onOpenTask,
                        Consumer<LocalDate> onOpenPlannerDate,
                        Consumer<LocalDate> onOpenDiaryDate,
                        Runnable onDataChanged,
                        Consumer<String> onSessionDeleted) {
        this.onOpenTask = onOpenTask;
        this.onOpenPlannerDate = onOpenPlannerDate;
        this.onOpenDiaryDate = onOpenDiaryDate;
        this.onDataChanged = onDataChanged;
        this.onSessionDeleted = onSessionDeleted;
    }

    public static AppNavigator noOp() {
        return NO_OP;
    }

    /** Switches to the Tasks tab, clears blocking filters if needed, and selects {@code taskId}. */
    public void openTask(String taskId) {
        if (taskId != null && !taskId.isBlank() && onOpenTask != null) {
            onOpenTask.accept(taskId);
        }
    }

    /** Switches to the Study Planner tab and navigates to {@code date}. */
    public void openPlannerDate(LocalDate date) {
        if (date != null && onOpenPlannerDate != null) {
            onOpenPlannerDate.accept(date);
        }
    }

    /** Switches to the Reflection Diary tab and opens {@code date} in Write mode. */
    public void openDiaryDate(LocalDate date) {
        if (date != null && onOpenDiaryDate != null) {
            onOpenDiaryDate.accept(date);
        }
    }

    /** Notifies listeners (such as an open singleton Profile window) that domain data changed. */
    public void notifyDataChanged() {
        if (onDataChanged != null) {
            onDataChanged.run();
        }
    }

    /** Notifies listeners when a study session is deleted so active-session timers and UI reset immediately. */
    public void notifySessionDeleted(String sessionId) {
        if (sessionId != null && !sessionId.isBlank() && onSessionDeleted != null) {
            onSessionDeleted.accept(sessionId);
        }
        notifyDataChanged();
    }
}
