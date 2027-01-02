package com.studysync.presentation.ui;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.OptionalDouble;
import java.util.Properties;
import java.util.Set;

/**
 * Per-machine UI preferences stored outside the H2 database at
 * {@code ~/.config/studysync/ui.properties} so visual settings never dirty
 * Google Drive sync state.
 */
@Component
public class UiPreferences {

    private static final Logger logger = LoggerFactory.getLogger(UiPreferences.class);

    public static final String TAB_CALENDAR = "calendar";
    public static final String TAB_PLANNER = "planner";
    public static final String TAB_DIARY = "diary";
    public static final String TAB_TASKS = "tasks";
    public static final List<String> DEFAULT_TAB_ORDER = List.of(
            TAB_CALENDAR, TAB_PLANNER, TAB_DIARY, TAB_TASKS);

    public static final String DIVIDER_CALENDAR = "calendar";
    public static final String DIVIDER_PLANNER = "planner";
    public static final String DIVIDER_DIARY = "diary";
    public static final String DIVIDER_TASKS = "tasks";

    private static final String KEY_THEME_MODE = "theme.mode";
    private static final String KEY_WINDOW_WIDTH = "window.width";
    private static final String KEY_WINDOW_HEIGHT = "window.height";
    private static final String KEY_WINDOW_X = "window.x";
    private static final String KEY_WINDOW_Y = "window.y";
    private static final String KEY_WINDOW_MAXIMIZED = "window.maximized";
    private static final String KEY_TABS_ORDER = "tabs.order";
    private static final String KEY_DIVIDER_PREFIX = "divider.";

    public enum ThemeMode {
        SYSTEM("System"),
        LIGHT("Light"),
        DARK("Dark");

        private final String displayName;

        ThemeMode(String displayName) {
            this.displayName = displayName;
        }

        public String getDisplayName() {
            return displayName;
        }

        public ThemeMode next() {
            return switch (this) {
                case SYSTEM -> LIGHT;
                case LIGHT -> DARK;
                case DARK -> SYSTEM;
            };
        }

        @Override
        public String toString() {
            return displayName;
        }

        public static ThemeMode parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return SYSTEM;
            }
            try {
                return ThemeMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                return SYSTEM;
            }
        }
    }

    public record WindowBounds(
            double width,
            double height,
            Double x,
            Double y,
            boolean maximized) {
    }

    private final Path filePath;
    private final boolean persistToDisk;
    private final Properties properties = new Properties();

    public UiPreferences() {
        this(defaultPath(), true);
    }

    public UiPreferences(Path filePath) {
        this(filePath != null ? filePath : defaultPath(), true);
    }

    private UiPreferences(Path filePath, boolean persistToDisk) {
        this.filePath = filePath;
        this.persistToDisk = persistToDisk;
        if (persistToDisk) {
            load();
        }
    }

    /** Creates an ephemeral in-memory preferences instance for unit tests that must not touch disk. */
    public static UiPreferences inMemory() {
        return new UiPreferences(null, false);
    }

    public static Path defaultPath() {
        return Path.of(System.getProperty("user.home"), ".config", "studysync", "ui.properties");
    }

    public Path getFilePath() {
        return filePath;
    }

    public synchronized ThemeMode getThemeMode() {
        return ThemeMode.parse(properties.getProperty(KEY_THEME_MODE));
    }

    public synchronized void setThemeMode(ThemeMode mode) {
        ThemeMode effective = mode != null ? mode : ThemeMode.SYSTEM;
        properties.setProperty(KEY_THEME_MODE, effective.name());
        save();
    }

    public synchronized WindowBounds getWindowBounds(double defaultWidth, double defaultHeight) {
        double width = parseBoundedDouble(properties.getProperty(KEY_WINDOW_WIDTH), 900, 10000)
                .orElse(defaultWidth);
        double height = parseBoundedDouble(properties.getProperty(KEY_WINDOW_HEIGHT), 600, 10000)
                .orElse(defaultHeight);
        OptionalDouble x = parseFiniteDouble(properties.getProperty(KEY_WINDOW_X));
        OptionalDouble y = parseFiniteDouble(properties.getProperty(KEY_WINDOW_Y));
        boolean maximized = Boolean.parseBoolean(properties.getProperty(KEY_WINDOW_MAXIMIZED, "false"));
        return new WindowBounds(
                width,
                height,
                x.isPresent() && y.isPresent() ? x.getAsDouble() : null,
                x.isPresent() && y.isPresent() ? y.getAsDouble() : null,
                maximized);
    }

    public synchronized void setWindowBounds(double width, double height, Double x, Double y, boolean maximized) {
        if (Double.isFinite(width) && width >= 900) {
            properties.setProperty(KEY_WINDOW_WIDTH, formatDouble(width));
        }
        if (Double.isFinite(height) && height >= 600) {
            properties.setProperty(KEY_WINDOW_HEIGHT, formatDouble(height));
        }
        if (x != null && y != null && Double.isFinite(x) && Double.isFinite(y)) {
            properties.setProperty(KEY_WINDOW_X, formatDouble(x));
            properties.setProperty(KEY_WINDOW_Y, formatDouble(y));
        }
        properties.setProperty(KEY_WINDOW_MAXIMIZED, Boolean.toString(maximized));
        save();
    }

    public synchronized List<String> getTabOrder() {
        String raw = properties.getProperty(KEY_TABS_ORDER);
        if (raw == null || raw.isBlank()) {
            return DEFAULT_TAB_ORDER;
        }
        Set<String> valid = new LinkedHashSet<>(DEFAULT_TAB_ORDER);
        List<String> normalized = new ArrayList<>();
        for (String token : raw.split(",")) {
            String trimmed = token.trim().toLowerCase(Locale.ROOT);
            if (valid.contains(trimmed) && !normalized.contains(trimmed)) {
                normalized.add(trimmed);
            }
        }
        for (String canonical : DEFAULT_TAB_ORDER) {
            if (!normalized.contains(canonical)) {
                normalized.add(canonical);
            }
        }
        return List.copyOf(normalized);
    }

    public synchronized void setTabOrder(List<String> tabIds) {
        if (tabIds == null || tabIds.isEmpty()) {
            return;
        }
        Set<String> valid = new LinkedHashSet<>(DEFAULT_TAB_ORDER);
        List<String> normalized = new ArrayList<>();
        for (String id : tabIds) {
            if (id != null) {
                String trimmed = id.trim().toLowerCase(Locale.ROOT);
                if (valid.contains(trimmed) && !normalized.contains(trimmed)) {
                    normalized.add(trimmed);
                }
            }
        }
        for (String canonical : DEFAULT_TAB_ORDER) {
            if (!normalized.contains(canonical)) {
                normalized.add(canonical);
            }
        }
        properties.setProperty(KEY_TABS_ORDER, String.join(",", normalized));
        save();
    }

    public synchronized double getDividerPosition(String key, double defaultPosition) {
        if (key == null || key.isBlank()) {
            return defaultPosition;
        }
        return parseBoundedDouble(properties.getProperty(KEY_DIVIDER_PREFIX + key), 0.1, 0.9)
                .orElse(defaultPosition);
    }

    public synchronized void setDividerPosition(String key, double position) {
        if (key == null || key.isBlank() || !Double.isFinite(position)) {
            return;
        }
        double clamped = Math.max(0.1, Math.min(0.9, position));
        properties.setProperty(KEY_DIVIDER_PREFIX + key, String.format(Locale.ROOT, "%.4f", clamped));
        save();
    }

    private void load() {
        properties.clear();
        if (!Files.isRegularFile(filePath)) {
            return;
        }
        try (InputStream in = Files.newInputStream(filePath)) {
            properties.load(in);
        } catch (IOException | IllegalArgumentException ex) {
            logger.warn("Unable to read UI preferences from {}; using defaults: {}", filePath, ex.getMessage());
            properties.clear();
        }
    }

    private void save() {
        if (!persistToDisk || filePath == null) {
            return;
        }
        Path temp = null;
        try {
            Path parent = filePath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            temp = Files.createTempFile(parent != null ? parent : Path.of("."), "ui-", ".properties.tmp");
            try (OutputStream out = Files.newOutputStream(temp)) {
                properties.store(out, "StudySync per-machine UI preferences");
            }
            try {
                Files.move(temp, filePath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(temp, filePath, StandardCopyOption.REPLACE_EXISTING);
            }
            temp = null;
        } catch (IOException ex) {
            logger.warn("Unable to save UI preferences to {}: {}", filePath, ex.getMessage());
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException cleanupEx) {
                    logger.debug("Unable to delete temporary UI preferences file {}: {}", temp, cleanupEx.getMessage());
                }
            }
        }
    }

    private static OptionalDouble parseFiniteDouble(String raw) {
        if (raw == null || raw.isBlank()) {
            return OptionalDouble.empty();
        }
        try {
            double value = Double.parseDouble(raw.trim());
            return Double.isFinite(value) ? OptionalDouble.of(value) : OptionalDouble.empty();
        } catch (NumberFormatException ex) {
            return OptionalDouble.empty();
        }
    }

    private static OptionalDouble parseBoundedDouble(String raw, double min, double max) {
        OptionalDouble parsed = parseFiniteDouble(raw);
        if (parsed.isEmpty()) {
            return OptionalDouble.empty();
        }
        double value = parsed.getAsDouble();
        return value >= min && value <= max ? OptionalDouble.of(value) : OptionalDouble.empty();
    }

    private static String formatDouble(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
