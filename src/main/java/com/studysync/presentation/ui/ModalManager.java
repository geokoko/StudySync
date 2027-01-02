package com.studysync.presentation.ui;

import com.studysync.presentation.ui.components.TaskStyleUtils;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.ComboBoxBase;
import javafx.scene.control.Control;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.TextInputControl;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

/**
 * Unified, stackable modal manager built over {@code StudySyncUI}'s overlay layer.
 *
 * <p>Disables the background root while any modal is open (enforcing a strict
 * focus trap), supports nested/stacked modals, closes the topmost modal on
 * {@code Esc}, moves initial focus into the modal, and restores focus to the
 * previous control when the modal closes.</p>
 */
public class ModalManager {

    private record ModalEntry(
            Node content,
            Node previousFocusOwner,
            Node initialFocus,
            Runnable onCancel,
            boolean dismissOnBackdrop) {
    }

    private final StackPane overlayLayer;
    private final Node backgroundRoot;
    private final Deque<ModalEntry> stack = new ArrayDeque<>();
    private Scene attachedScene;

    public ModalManager(StackPane overlayLayer, Node backgroundRoot) {
        this.overlayLayer = Objects.requireNonNull(overlayLayer, "overlayLayer");
        this.backgroundRoot = Objects.requireNonNull(backgroundRoot, "backgroundRoot");

        overlayLayer.getStyleClass().add("modal-scrim");
        overlayLayer.setAlignment(Pos.CENTER);
        overlayLayer.setVisible(false);
        overlayLayer.setManaged(false);
        overlayLayer.setOnMouseClicked(event -> {
            if (event.getTarget() == overlayLayer && !stack.isEmpty()) {
                ModalEntry top = stack.peek();
                if (top.dismissOnBackdrop()) {
                    cancelTop();
                }
            }
            event.consume();
        });
    }

    /** Installs the scene-level {@code Esc} handler so {@code Esc} closes the topmost modal from any focused node. */
    public void attachToScene(Scene scene) {
        if (scene == null || scene == attachedScene) {
            return;
        }
        attachedScene = scene;
        scene.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ESCAPE && isOpen()) {
                if (hasOpenPopup(scene.getFocusOwner())) {
                    return;
                }
                event.consume();
                cancelTop();
            }
        });
    }

    public boolean isOpen() {
        return !stack.isEmpty();
    }

    public int depth() {
        return stack.size();
    }

    public Node topContent() {
        ModalEntry top = stack.peek();
        return top != null ? top.content() : null;
    }

    public boolean isTopContent(Node content) {
        ModalEntry top = stack.peek();
        return top != null && top.content() == content;
    }

    public boolean contains(Node content) {
        return stack.stream().anyMatch(entry -> entry.content() == content);
    }

    /**
     * Pops any modals stacked above {@code content} until {@code content} is visible on top again.
     *
     * @return {@code true} if {@code content} was present on the stack
     */
    public boolean reveal(Node content) {
        if (!contains(content)) {
            return false;
        }
        while (!stack.isEmpty() && stack.peek().content() != content) {
            ModalEntry popped = stack.poll();
            overlayLayer.getChildren().remove(popped.content());
        }
        ModalEntry top = stack.peek();
        if (top != null) {
            top.content().setVisible(true);
            top.content().setDisable(false);
            overlayLayer.setVisible(true);
            overlayLayer.setManaged(true);
            Node focusTarget = top.initialFocus() != null ? top.initialFocus() : findFirstFocusable(top.content());
            if (focusTarget != null) {
                focusTarget.requestFocus();
                Platform.runLater(focusTarget::requestFocus);
            }
        }
        return true;
    }

    /** Opens a modal with default cancel behavior ({@link #closeTop()}) and no backdrop dismissal. */
    public void show(Node content) {
        show(content, null, null, false);
    }

    /**
     * Pushes a modal onto the overlay stack.
     *
     * @param content           modal card or scroll wrapper
     * @param initialFocus      optional control to receive focus; falls back to the first focusable input/button
     * @param onCancel          optional callback invoked on {@code Esc} or backdrop dismissal (defaults to {@link #closeTop()})
     * @param dismissOnBackdrop whether clicking the dark scrim outside the modal cancels it
     */
    public void show(Node content, Node initialFocus, Runnable onCancel, boolean dismissOnBackdrop) {
        Objects.requireNonNull(content, "content");
        Scene scene = overlayLayer.getScene() != null ? overlayLayer.getScene() : attachedScene;
        if (scene != null && attachedScene == null) {
            attachToScene(scene);
        }
        if (isTopContent(content)) {
            content.setVisible(true);
            content.setDisable(false);
            overlayLayer.setVisible(true);
            overlayLayer.setManaged(true);
            Node focusTarget = initialFocus != null ? initialFocus : findFirstFocusable(content);
            if (focusTarget != null) {
                focusTarget.requestFocus();
                Platform.runLater(focusTarget::requestFocus);
            }
            return;
        }
        if (contains(content)) {
            reveal(content);
            return;
        }
        Node previousFocus = scene != null ? scene.getFocusOwner() : null;

        if (stack.isEmpty()) {
            backgroundRoot.setDisable(true);
        } else {
            ModalEntry underneath = stack.peek();
            underneath.content().setVisible(false);
            underneath.content().setDisable(true);
        }

        ModalEntry entry = new ModalEntry(
                content,
                previousFocus,
                initialFocus,
                onCancel != null ? onCancel : this::closeTop,
                dismissOnBackdrop);
        stack.push(entry);

        if (!overlayLayer.getChildren().contains(content)) {
            overlayLayer.getChildren().add(content);
        }
        overlayLayer.setVisible(true);
        overlayLayer.setManaged(true);

        Node focusTarget = initialFocus != null ? initialFocus : findFirstFocusable(content);
        if (focusTarget != null) {
            focusTarget.requestFocus();
            Platform.runLater(focusTarget::requestFocus);
        }
    }

    /** Triggers the topmost modal's cancel handler (invoked on {@code Esc}). */
    public void cancelTop() {
        ModalEntry top = stack.peek();
        if (top != null) {
            top.onCancel().run();
        }
    }

    /** Pops the topmost modal, revealing any modal underneath or re-enabling the main UI and restoring focus. */
    public void closeTop() {
        ModalEntry closed = stack.poll();
        if (closed == null) {
            return;
        }
        overlayLayer.getChildren().remove(closed.content());

        if (!stack.isEmpty()) {
            ModalEntry underneath = stack.peek();
            underneath.content().setVisible(true);
            underneath.content().setDisable(false);
            Node restoreTarget = isFocusableInScene(closed.previousFocusOwner())
                    ? closed.previousFocusOwner()
                    : (underneath.initialFocus() != null ? underneath.initialFocus() : findFirstFocusable(underneath.content()));
            if (restoreTarget != null) {
                restoreTarget.requestFocus();
            }
            return;
        }

        overlayLayer.setVisible(false);
        overlayLayer.setManaged(false);
        backgroundRoot.setDisable(false);
        if (isFocusableInScene(closed.previousFocusOwner())) {
            closed.previousFocusOwner().requestFocus();
        }
    }

    /**
     * Opens a standardized confirmation modal with Cancel on the left and the primary action on the right.
     */
    public void confirm(String title, String message, String confirmLabel, String confirmStyleClass,
                        Runnable onConfirm) {
        VBox card = new VBox(14);
        card.setPadding(new Insets(22));
        card.getStyleClass().add("modal-card");
        card.setMaxWidth(440);
        card.setMaxHeight(Region.USE_PREF_SIZE);

        Label titleLabel = new Label(title);
        titleLabel.setWrapText(true);
        TaskStyleUtils.fontBold(titleLabel, 17);

        Label messageLabel = new Label(message);
        messageLabel.setWrapText(true);
        messageLabel.setMinHeight(Region.USE_PREF_SIZE);
        TaskStyleUtils.fontNormal(messageLabel, 13);

        Button cancelBtn = new Button("Cancel");
        cancelBtn.getStyleClass().addAll("btn-cancel", "btn-modal");
        cancelBtn.setOnAction(e -> closeTop());

        Button confirmBtn = new Button(confirmLabel);
        confirmBtn.getStyleClass().addAll(
                confirmStyleClass != null && !confirmStyleClass.isBlank() ? confirmStyleClass : "btn-primary",
                "btn-modal");
        confirmBtn.setDefaultButton(true);
        confirmBtn.setOnAction(e -> {
            closeTop();
            if (onConfirm != null) {
                onConfirm.run();
            }
        });

        HBox buttons = new HBox(10, cancelBtn, confirmBtn);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        card.getChildren().addAll(titleLabel, messageLabel, buttons);
        show(card, confirmBtn, this::closeTop, false);
    }

    /** Opens a standardized single-action error/notice modal. */
    public void showError(String title, String message) {
        VBox card = new VBox(14);
        card.setPadding(new Insets(22));
        card.getStyleClass().add("modal-card");
        card.setMaxWidth(440);
        card.setMaxHeight(Region.USE_PREF_SIZE);

        Label titleLabel = new Label(title);
        titleLabel.setWrapText(true);
        TaskStyleUtils.fontBold(titleLabel, 17);
        TaskStyleUtils.textColor(titleLabel, TaskStyleUtils.COLOR_DANGER);

        Label messageLabel = new Label(message != null && !message.isBlank()
                ? message : "An unexpected error occurred.");
        messageLabel.setWrapText(true);
        messageLabel.setMinHeight(Region.USE_PREF_SIZE);
        TaskStyleUtils.fontNormal(messageLabel, 13);

        Button okBtn = new Button("OK");
        okBtn.getStyleClass().addAll("btn-primary", "btn-modal");
        okBtn.setDefaultButton(true);
        okBtn.setOnAction(e -> closeTop());

        HBox buttons = new HBox(okBtn);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        card.getChildren().addAll(titleLabel, messageLabel, buttons);
        show(card, okBtn, this::closeTop, true);
    }

    private static boolean hasOpenPopup(Node focusOwner) {
        for (Node n = focusOwner; n != null; n = n.getParent()) {
            if (n instanceof ComboBoxBase<?> combo && combo.isShowing()) {
                return true;
            }
            if (n instanceof MenuButton menu && menu.isShowing()) {
                return true;
            }
            if (n instanceof ChoiceBox<?> choice && choice.isShowing()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isFocusableInScene(Node node) {
        return node != null && node.getScene() != null && !node.isDisabled() && node.isVisible();
    }

    private static Node findFirstFocusable(Node root) {
        Node textInput = findMatching(root, node -> node instanceof TextInputControl
                && !node.isDisabled() && node.isVisible() && node.isFocusTraversable());
        if (textInput != null) {
            return textInput;
        }
        return findMatching(root, node -> node instanceof Control
                && !node.isDisabled() && node.isVisible() && node.isFocusTraversable());
    }

    private static Node findMatching(Node node, java.util.function.Predicate<Node> predicate) {
        if (predicate.test(node)) {
            return node;
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                Node found = findMatching(child, predicate);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }
}
