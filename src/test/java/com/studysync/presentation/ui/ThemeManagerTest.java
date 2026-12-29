package com.studysync.presentation.ui;

import javafx.application.Application;
import javafx.application.ColorScheme;
import javafx.application.Platform;
import javafx.beans.property.SimpleObjectProperty;
import javafx.scene.Scene;
import javafx.scene.chart.BarChart;
import javafx.scene.chart.CategoryAxis;
import javafx.scene.chart.LineChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuButton;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Separator;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ThemeManagerTest {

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
    void switchesLightDarkAndSystemLiveAcrossMultipleRegisteredScenes(@TempDir Path tempDir) throws Exception {
        UiPreferences prefs = new UiPreferences(tempDir.resolve("ui.properties"));
        SimpleObjectProperty<ColorScheme> osScheme = new SimpleObjectProperty<>(ColorScheme.LIGHT);

        onFx(() -> {
            ThemeManager themeManager = new ThemeManager(prefs, osScheme);
            VBox mainRoot = new VBox(
                    new Label("Main"),
                    new Button("Click"),
                    new CheckBox("Done"),
                    new RadioButton("Choice"),
                    new TextField("Input"),
                    new TextArea("Notes"),
                    new DatePicker(),
                    new ComboBox<>(),
                    new Hyperlink("Link"),
                    new MenuButton("More"),
                    new ProgressBar(0.5),
                    new Separator(),
                    new TitledPane("Details", new Label("Body")),
                    new ListView<>(),
                    new TabPane(new Tab("One", new Label("Tab body"))),
                    new SplitPane(new ScrollPane(new Label("Left")), new Label("Right")));
            VBox profileRoot = new VBox(
                    new Label("Profile"),
                    new LineChart<>(new CategoryAxis(), new NumberAxis(1, 5, 1)),
                    new BarChart<>(new CategoryAxis(), new NumberAxis()));
            Scene mainScene = new Scene(mainRoot, 600, 500);
            Scene profileScene = new Scene(profileRoot, 600, 500);

            themeManager.registerScene(mainScene);
            themeManager.registerScene(profileScene);

            assertFalse(themeManager.isDark());
            assertTrue(mainRoot.getStyleClass().contains(ThemeManager.CLASS_LIGHT));
            assertTrue(profileRoot.getStyleClass().contains(ThemeManager.CLASS_LIGHT));
            assertNotNull(Application.getUserAgentStylesheet());
            mainRoot.applyCss();
            profileRoot.applyCss();

            // Live OS switch updates both scenes in SYSTEM mode.
            osScheme.set(ColorScheme.DARK);
            assertTrue(themeManager.isDark());
            assertTrue(mainRoot.getStyleClass().contains(ThemeManager.CLASS_DARK));
            assertTrue(profileRoot.getStyleClass().contains(ThemeManager.CLASS_DARK));
            mainRoot.applyCss();
            profileRoot.applyCss();

            // Explicit LIGHT overrides dark OS scheme and persists.
            themeManager.setThemeMode(UiPreferences.ThemeMode.LIGHT);
            assertFalse(themeManager.isDark());
            assertEquals(UiPreferences.ThemeMode.LIGHT, prefs.getThemeMode());
            assertTrue(mainRoot.getStyleClass().contains(ThemeManager.CLASS_LIGHT));
            assertFalse(mainRoot.getStyleClass().contains(ThemeManager.CLASS_DARK));

            // Explicit DARK overrides light OS scheme and persists.
            osScheme.set(ColorScheme.LIGHT);
            themeManager.setThemeMode(UiPreferences.ThemeMode.DARK);
            assertTrue(themeManager.isDark());
            assertEquals(UiPreferences.ThemeMode.DARK, prefs.getThemeMode());
            assertTrue(mainRoot.getStyleClass().contains(ThemeManager.CLASS_DARK));
            assertTrue(profileRoot.getStyleClass().contains(ThemeManager.CLASS_DARK));
            mainRoot.applyCss();
            profileRoot.applyCss();

            // Cycling DARK -> SYSTEM reverts to current OS scheme (LIGHT).
            assertEquals(UiPreferences.ThemeMode.SYSTEM, themeManager.cycleThemeMode());
            assertFalse(themeManager.isDark());
            assertTrue(mainRoot.getStyleClass().contains(ThemeManager.CLASS_LIGHT));
        });
    }

    private static void onFx(Runnable action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(action, null);
        Platform.runLater(task);
        task.get(10, TimeUnit.SECONDS);
    }
}
