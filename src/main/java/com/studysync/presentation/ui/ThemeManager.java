package com.studysync.presentation.ui;

import atlantafx.base.theme.PrimerDark;
import atlantafx.base.theme.PrimerLight;
import javafx.application.Application;
import javafx.application.ColorScheme;
import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.value.ObservableValue;
import javafx.collections.ObservableList;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.DialogPane;
import javafx.scene.text.Font;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Coordinates Light, Dark, and OS-following System themes across the main and
 * Profile windows using AtlantaFX Primer stylesheets plus StudySync's semantic
 * CSS token classes ({@code .theme-light} / {@code .theme-dark}).
 */
@Component
public class ThemeManager {

    private static final Logger logger = LoggerFactory.getLogger(ThemeManager.class);

    public static final String CLASS_LIGHT = "theme-light";
    public static final String CLASS_DARK = "theme-dark";
    private static final String STYLES_CSS = "/styles.css";
    private static final String THEME_DARK_CSS = "/theme-dark.css";
    private static final String[] BUNDLED_FONTS = {
            "/fonts/Roboto-Regular.ttf",
            "/fonts/Roboto-Bold.ttf",
            "/fonts/NotoEmoji-Regular.ttf"
    };
    private static final AtomicBoolean FONTS_LOADED = new AtomicBoolean(false);

    /** Loads the bundled Roboto and Noto Emoji fonts into JavaFX exactly once per JVM. */
    public static void loadBundledFontsOnce() {
        if (!FONTS_LOADED.compareAndSet(false, true)) {
            return;
        }
        for (String fontPath : BUNDLED_FONTS) {
            try (InputStream fontStream = ThemeManager.class.getResourceAsStream(fontPath)) {
                if (fontStream != null) {
                    Font loadedFont = Font.loadFont(fontStream, 12);
                    if (loadedFont != null) {
                        logger.info("Loaded font: {} ({})", loadedFont.getName(), fontPath);
                    } else {
                        logger.warn("Failed to load font from: {}", fontPath);
                    }
                } else {
                    logger.warn("Font resource not found: {}", fontPath);
                }
            } catch (Exception e) {
                logger.warn("Error loading font {}: {}", fontPath, e.getMessage());
            }
        }
    }

    private final UiPreferences preferences;
    private final ObjectProperty<UiPreferences.ThemeMode> themeMode = new SimpleObjectProperty<>(UiPreferences.ThemeMode.SYSTEM);
    private final ReadOnlyBooleanWrapper dark = new ReadOnlyBooleanWrapper(false);
    private final List<WeakReference<Scene>> registeredScenes = new ArrayList<>();
    private final List<WeakReference<DialogPane>> registeredDialogPanes = new ArrayList<>();
    private final ObservableValue<ColorScheme> systemColorScheme;
    private boolean osListenerAttached;
    private String lastAppliedUserAgentStylesheet;

    @Autowired
    public ThemeManager(UiPreferences preferences) {
        this(preferences, null);
    }

    public ThemeManager(UiPreferences preferences, ObservableValue<ColorScheme> systemColorSchemeOverride) {
        this.preferences = Objects.requireNonNull(preferences, "preferences");
        this.systemColorScheme = systemColorSchemeOverride;
        this.themeMode.set(preferences.getThemeMode());
    }

    public UiPreferences.ThemeMode getThemeMode() {
        return themeMode.get();
    }

    public ObjectProperty<UiPreferences.ThemeMode> themeModeProperty() {
        return themeMode;
    }

    public boolean isDark() {
        return dark.get();
    }

    public ReadOnlyBooleanProperty darkProperty() {
        return dark.getReadOnlyProperty();
    }

    /** Persists {@code mode} and immediately updates every registered scene. */
    public void setThemeMode(UiPreferences.ThemeMode mode) {
        UiPreferences.ThemeMode effective = mode != null ? mode : UiPreferences.ThemeMode.SYSTEM;
        preferences.setThemeMode(effective);
        themeMode.set(effective);
        applyCurrentTheme();
    }

    /** Cycles {@code System -> Light -> Dark -> System}. */
    public UiPreferences.ThemeMode cycleThemeMode() {
        UiPreferences.ThemeMode next = getThemeMode().next();
        setThemeMode(next);
        return next;
    }

    /** Attaches {@code styles.css}, registers {@code scene} for live theme updates, and applies the current theme. */
    public void registerScene(Scene scene) {
        if (scene == null) {
            return;
        }
        loadBundledFontsOnce();
        ensureOsListenerAttached();
        boolean alreadyTracked = false;
        for (Iterator<WeakReference<Scene>> it = registeredScenes.iterator(); it.hasNext(); ) {
            Scene existing = it.next().get();
            if (existing == null) {
                it.remove();
            } else if (existing == scene) {
                alreadyTracked = true;
            }
        }
        if (!alreadyTracked) {
            registeredScenes.add(new WeakReference<>(scene));
        }
        applyCurrentTheme();
    }

    /** Applies StudySync's stylesheets and tracks an OS-level native dialog/alert for live theme updates. */
    public void styleDialogPane(DialogPane pane) {
        if (pane == null) {
            return;
        }
        loadBundledFontsOnce();
        ensureOsListenerAttached();
        boolean alreadyTracked = false;
        for (Iterator<WeakReference<DialogPane>> it = registeredDialogPanes.iterator(); it.hasNext(); ) {
            DialogPane existing = it.next().get();
            if (existing == null) {
                it.remove();
            } else if (existing == pane) {
                alreadyTracked = true;
            }
        }
        if (!alreadyTracked) {
            registeredDialogPanes.add(new WeakReference<>(pane));
        }
        applyCurrentTheme();
    }

    public void applyCurrentTheme() {
        ensureOsListenerAttached();
        boolean shouldBeDark = resolveDark(getThemeMode());
        dark.set(shouldBeDark);

        String uaStylesheet = shouldBeDark
                ? new PrimerDark().getUserAgentStylesheet()
                : new PrimerLight().getUserAgentStylesheet();
        if (!Objects.equals(uaStylesheet, lastAppliedUserAgentStylesheet)) {
            try {
                Application.setUserAgentStylesheet(uaStylesheet);
                lastAppliedUserAgentStylesheet = uaStylesheet;
            } catch (Exception ex) {
                logger.warn("Unable to apply AtlantaFX user-agent stylesheet; falling back to Modena", ex);
                Application.setUserAgentStylesheet(Application.STYLESHEET_MODENA);
                lastAppliedUserAgentStylesheet = Application.STYLESHEET_MODENA;
            }
        }

        for (Iterator<WeakReference<Scene>> it = registeredScenes.iterator(); it.hasNext(); ) {
            Scene scene = it.next().get();
            if (scene == null) {
                it.remove();
                continue;
            }
            applyThemeStylesheets(scene.getStylesheets(), shouldBeDark);
            applyThemeClass(scene.getRoot(), shouldBeDark);
        }

        for (Iterator<WeakReference<DialogPane>> it = registeredDialogPanes.iterator(); it.hasNext(); ) {
            DialogPane pane = it.next().get();
            if (pane == null) {
                it.remove();
                continue;
            }
            applyThemeStylesheets(pane.getStylesheets(), shouldBeDark);
            applyThemeClass(pane, shouldBeDark);
        }
    }

    private void applyThemeStylesheets(ObservableList<String> stylesheets, boolean isDark) {
        String appStylesheet = getClass().getResource(STYLES_CSS).toExternalForm();
        String darkStylesheet = getClass().getResource(THEME_DARK_CSS).toExternalForm();
        if (!stylesheets.contains(appStylesheet)) {
            stylesheets.add(appStylesheet);
        }
        if (isDark) {
            int appIndex = stylesheets.indexOf(appStylesheet);
            int darkIndex = stylesheets.indexOf(darkStylesheet);
            if (darkIndex < 0) {
                stylesheets.add(darkStylesheet);
            } else if (darkIndex < appIndex) {
                stylesheets.remove(darkStylesheet);
                stylesheets.add(darkStylesheet);
            }
        } else {
            stylesheets.remove(darkStylesheet);
        }
    }

    private void ensureOsListenerAttached() {
        if (osListenerAttached) {
            return;
        }
        ObservableValue<ColorScheme> source = systemColorScheme != null
                ? systemColorScheme
                : safePlatformColorScheme();
        if (source != null) {
            source.addListener((obs, oldScheme, newScheme) -> {
                if (getThemeMode() == UiPreferences.ThemeMode.SYSTEM) {
                    if (Platform.isFxApplicationThread()) {
                        applyCurrentTheme();
                    } else {
                        Platform.runLater(this::applyCurrentTheme);
                    }
                }
            });
            osListenerAttached = true;
        }
    }

    private boolean resolveDark(UiPreferences.ThemeMode mode) {
        return switch (mode) {
            case DARK -> true;
            case LIGHT -> false;
            case SYSTEM -> {
                ObservableValue<ColorScheme> source = systemColorScheme != null
                        ? systemColorScheme
                        : safePlatformColorScheme();
                yield source != null && source.getValue() == ColorScheme.DARK;
            }
        };
    }

    private static ObservableValue<ColorScheme> safePlatformColorScheme() {
        try {
            return Platform.getPreferences().colorSchemeProperty();
        } catch (Exception ex) {
            return null;
        }
    }

    private static void applyThemeClass(Parent root, boolean isDark) {
        if (root == null) {
            return;
        }
        root.getStyleClass().removeAll(CLASS_LIGHT, CLASS_DARK);
        root.getStyleClass().add(isDark ? CLASS_DARK : CLASS_LIGHT);
    }
}
