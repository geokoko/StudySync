package com.studysync.presentation.ui.components;

import javafx.scene.Node;

public interface RefreshablePanel {
    Node getView();

    void updateDisplay();

    /**
     * Persists any editor state that has not reached the database yet.
     *
     * @return {@code false} when shutdown or another destructive transition
     *         must stop so the user can retry without losing their work
     */
    default boolean flushPendingChanges() {
        return true;
    }

    /** Context-aware primary creation shortcut ({@code Ctrl+N}) for the active tab. */
    default void onNewAction() {
    }

    /** Context-aware search focus shortcut ({@code Ctrl+F}) for the active tab. */
    default void onSearchAction() {
    }

    /** Persists per-machine layout preferences (such as split-pane divider ratios) when closing. */
    default void saveLayoutPreferences() {
    }
}
