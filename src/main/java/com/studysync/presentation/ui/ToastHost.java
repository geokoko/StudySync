package com.studysync.presentation.ui;

import com.studysync.presentation.ui.components.TaskStyleUtils;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

/**
 * Non-blocking bottom-right toast stack for save, export, and sync outcomes.
 * Empty area is mouse-transparent ({@code pickOnBounds = false}) so underlying
 * controls stay fully interactive.
 */
public class ToastHost extends VBox {

    public enum Kind {
        INFO("toast-info", "\u2139"),
        SUCCESS("toast-success", "\u2713"),
        ERROR("toast-error", "\u26A0");

        final String styleClass;
        final String icon;

        Kind(String styleClass, String icon) {
            this.styleClass = styleClass;
            this.icon = icon;
        }
    }

    private static final int MAX_VISIBLE = 4;
    private static final Duration DEFAULT_INFO_DURATION = Duration.seconds(3.5);
    private static final Duration DEFAULT_ERROR_DURATION = Duration.seconds(6.0);

    private final Duration infoDuration;
    private final Duration errorDuration;

    public ToastHost() {
        this(DEFAULT_INFO_DURATION, DEFAULT_ERROR_DURATION);
    }

    public ToastHost(Duration infoDuration, Duration errorDuration) {
        super(8);
        this.infoDuration = infoDuration != null ? infoDuration : DEFAULT_INFO_DURATION;
        this.errorDuration = errorDuration != null ? errorDuration : DEFAULT_ERROR_DURATION;

        setAlignment(Pos.BOTTOM_RIGHT);
        setPickOnBounds(false);
        setFillWidth(false);
        setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        getStyleClass().add("toast-host");
    }

    public void info(String message) {
        show(Kind.INFO, message);
    }

    public void success(String message) {
        show(Kind.SUCCESS, message);
    }

    public void error(String message) {
        show(Kind.ERROR, message);
    }

    public void show(Kind kind, String message) {
        if (message == null || message.isBlank()) {
            return;
        }
        Kind effectiveKind = kind != null ? kind : Kind.INFO;
        Runnable action = () -> addToast(effectiveKind, message.trim());
        if (Platform.isFxApplicationThread()) {
            action.run();
        } else {
            Platform.runLater(action);
        }
    }

    private void addToast(Kind kind, String message) {
        while (getChildren().size() >= MAX_VISIBLE) {
            getChildren().removeFirst();
        }

        Label icon = TaskStyleUtils.iconLabel(kind.icon, 13);
        Label text = new Label(message);
        text.setWrapText(true);
        text.setMaxWidth(320);
        TaskStyleUtils.fontNormal(text, 12);
        HBox.setHgrow(text, Priority.ALWAYS);

        Button close = new Button("\u2715");
        close.setAccessibleText("Dismiss notification");
        close.setFocusTraversable(false);
        close.getStyleClass().add("toast-close");

        HBox pill = new HBox(10, icon, text, close);
        pill.setAlignment(Pos.CENTER_LEFT);
        pill.getStyleClass().addAll("toast-pill", kind.styleClass);

        Duration timeout = kind == Kind.ERROR ? errorDuration : infoDuration;
        PauseTransition autoDismiss = new PauseTransition(timeout);
        Runnable dismiss = () -> {
            autoDismiss.stop();
            getChildren().remove(pill);
        };
        autoDismiss.setOnFinished(e -> dismiss.run());
        close.setOnAction(e -> dismiss.run());

        getChildren().add(pill);
        autoDismiss.play();
    }
}
