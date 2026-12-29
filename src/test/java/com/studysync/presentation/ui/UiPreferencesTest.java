package com.studysync.presentation.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UiPreferencesTest {

    @Test
    void roundTripsThemeBoundsTabOrderAndDividers(@TempDir Path tempDir) {
        Path file = tempDir.resolve("config/ui.properties");
        UiPreferences prefs = new UiPreferences(file);

        assertEquals(UiPreferences.ThemeMode.SYSTEM, prefs.getThemeMode());
        assertEquals(UiPreferences.DEFAULT_TAB_ORDER, prefs.getTabOrder());
        assertEquals(0.58, prefs.getDividerPosition(UiPreferences.DIVIDER_TASKS, 0.58), 1e-4);

        prefs.setThemeMode(UiPreferences.ThemeMode.DARK);
        prefs.setWindowBounds(1440, 900, 120.0, 80.0, true);
        prefs.setTabOrder(List.of(UiPreferences.TAB_TASKS, UiPreferences.TAB_PLANNER,
                UiPreferences.TAB_CALENDAR, UiPreferences.TAB_DIARY));
        prefs.setDividerPosition(UiPreferences.DIVIDER_TASKS, 0.63);
        prefs.setDividerPosition(UiPreferences.DIVIDER_CALENDAR, 0.71);

        UiPreferences reloaded = new UiPreferences(file);
        assertEquals(UiPreferences.ThemeMode.DARK, reloaded.getThemeMode());
        UiPreferences.WindowBounds bounds = reloaded.getWindowBounds(1200, 800);
        assertEquals(1440.0, bounds.width(), 0.1);
        assertEquals(900.0, bounds.height(), 0.1);
        assertEquals(120.0, bounds.x(), 0.1);
        assertEquals(80.0, bounds.y(), 0.1);
        assertTrue(bounds.maximized());
        assertEquals(List.of(UiPreferences.TAB_TASKS, UiPreferences.TAB_PLANNER,
                UiPreferences.TAB_CALENDAR, UiPreferences.TAB_DIARY), reloaded.getTabOrder());
        assertEquals(0.63, reloaded.getDividerPosition(UiPreferences.DIVIDER_TASKS, 0.58), 1e-4);
        assertEquals(0.71, reloaded.getDividerPosition(UiPreferences.DIVIDER_CALENDAR, 0.74), 1e-4);
    }

    @Test
    void missingOrCorruptFileFallsBackCleanlyToDefaults(@TempDir Path tempDir) throws Exception {
        Path corrupt = tempDir.resolve("ui.properties");
        Files.writeString(corrupt, """
                theme.mode=NOT_A_THEME
                window.width=abc
                window.height=-50
                window.x=NaN
                tabs.order=tasks,unknown,tasks
                divider.calendar=99.0
                """);

        UiPreferences prefs = new UiPreferences(corrupt);
        assertEquals(UiPreferences.ThemeMode.SYSTEM, prefs.getThemeMode());
        UiPreferences.WindowBounds bounds = prefs.getWindowBounds(1200, 800);
        assertEquals(1200.0, bounds.width(), 0.1);
        assertEquals(800.0, bounds.height(), 0.1);
        assertNull(bounds.x());
        assertNull(bounds.y());
        assertFalse(bounds.maximized());
        assertEquals(List.of(UiPreferences.TAB_TASKS, UiPreferences.TAB_CALENDAR,
                UiPreferences.TAB_PLANNER, UiPreferences.TAB_DIARY), prefs.getTabOrder());
        assertEquals(0.74, prefs.getDividerPosition(UiPreferences.DIVIDER_CALENDAR, 0.74), 1e-4);
    }
}
