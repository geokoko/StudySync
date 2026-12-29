package com.studysync.presentation.ui;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModalManagerAndToastTest {

    @BeforeAll
    static void startJavaFx() throws Exception {
        FutureTask<Void> ready = new FutureTask<>(() -> {
            Platform.setImplicitExit(false);
            return null;
        });
        try {
            Platform.startup(ready);
        } catch (IllegalStateException alreadyStarted) {
            Platform.runLater(ready);
        }
        ready.get(10, TimeUnit.SECONDS);
    }

    @Test
    void stacksModalsTrapsBackgroundClosesTopmostOnEscAndRestoresFocus() throws Exception {
        Stage[] stageHolder = new Stage[1];
        try {
            onFx(() -> {
                Button trigger = new Button("Open modal");
                VBox mainLayout = new VBox(trigger);
                StackPane overlay = new StackPane();
                StackPane root = new StackPane(mainLayout, overlay);

                ModalManager manager = new ModalManager(overlay, mainLayout);
                Scene scene = new Scene(root, 600, 400);
                manager.attachToScene(scene);

                Stage stage = new Stage();
                stage.setScene(scene);
                stage.show();
                stageHolder[0] = stage;

                trigger.requestFocus();
                assertSame(trigger, scene.getFocusOwner());

                TextField firstInput = new TextField();
                VBox modal1 = new VBox(new Label("Modal 1"), firstInput);
                manager.show(modal1, firstInput, manager::closeTop, false);

                assertTrue(manager.isOpen());
                assertEquals(1, manager.depth());
                assertTrue(mainLayout.isDisabled(), "Background must be disabled while modal is open");
                assertTrue(overlay.isVisible());

                // Push second stacked modal on top.
                TextField secondInput = new TextField();
                VBox modal2 = new VBox(new Label("Modal 2"), secondInput);
                manager.show(modal2, secondInput, manager::closeTop, false);

                assertEquals(2, manager.depth());
                assertFalse(modal1.isVisible(), "Underneath modal should hide while top modal is active");
                assertTrue(modal2.isVisible());

                // First Esc closes only modal 2 and reveals modal 1.
                KeyEvent esc1 = new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ESCAPE,
                        false, false, false, false);
                secondInput.fireEvent(esc1);
                assertEquals(1, manager.depth());
                assertTrue(modal1.isVisible());
                assertTrue(mainLayout.isDisabled());

                // Second Esc closes modal 1, re-enables mainLayout, and restores trigger focus.
                KeyEvent esc2 = new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ESCAPE,
                        false, false, false, false);
                firstInput.fireEvent(esc2);
                assertFalse(manager.isOpen());
                assertEquals(0, manager.depth());
                assertFalse(overlay.isVisible());
                assertFalse(mainLayout.isDisabled());
                assertSame(trigger, scene.getFocusOwner());
            });
        } finally {
            if (stageHolder[0] != null) {
                onFx(stageHolder[0]::close);
            }
        }
    }

    @Test
    void confirmModalUsesCancelLeftPrimaryRightOrderAndExecutesCallback() throws Exception {
        onFx(() -> {
            VBox mainLayout = new VBox();
            StackPane overlay = new StackPane();
            ModalManager manager = new ModalManager(overlay, mainLayout);
            AtomicBoolean confirmed = new AtomicBoolean(false);

            manager.confirm("Delete Item", "Are you sure?", "Delete", "btn-danger", () -> confirmed.set(true));

            assertTrue(manager.isOpen());
            List<Button> buttons = findButtons(manager.topContent());
            assertEquals(List.of("Cancel", "Delete"), buttons.stream().map(Button::getText).toList());
            assertTrue(buttons.get(1).isDefaultButton());

            buttons.get(1).fire();
            assertTrue(confirmed.get());
            assertFalse(manager.isOpen());
        });
    }

    @Test
    void toastHostIsMouseTransparentAndSupportsManualAndAutoDismiss() throws Exception {
        ToastHost[] hostHolder = new ToastHost[1];
        onFx(() -> {
            ToastHost host = new ToastHost(Duration.millis(80), Duration.millis(200));
            hostHolder[0] = host;
            assertFalse(host.isPickOnBounds(), "Empty ToastHost area must stay mouse-transparent");

            host.success("Saved successfully");
            host.error("Network error");
            assertEquals(2, host.getChildren().size());

            // Manually dismiss the error toast immediately.
            HBox errorPill = (HBox) host.getChildren().get(1);
            Button closeBtn = findButtons(errorPill).getFirst();
            closeBtn.fire();
            assertEquals(1, host.getChildren().size());
        });

        // Wait past the 80ms auto-dismiss timeout for the success toast.
        Thread.sleep(160);
        onFx(() -> assertEquals(0, hostHolder[0].getChildren().size()));
    }

    private static List<Button> findButtons(Node root) {
        List<Button> result = new ArrayList<>();
        if (root instanceof Button button) {
            result.add(button);
        }
        if (root instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                result.addAll(findButtons(child));
            }
        }
        return result;
    }

    private static void onFx(Runnable action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(action, null);
        Platform.runLater(task);
        task.get(10, TimeUnit.SECONDS);
    }
}
