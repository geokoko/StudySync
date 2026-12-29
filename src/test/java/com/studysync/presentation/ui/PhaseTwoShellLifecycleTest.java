package com.studysync.presentation.ui;

import com.studysync.domain.entity.StudyGoal;
import com.studysync.domain.entity.StudySession;
import com.studysync.domain.entity.Task;
import com.studysync.domain.service.CategoryService;
import com.studysync.domain.service.DateTimeService;
import com.studysync.domain.service.ScoreBreakdown;
import com.studysync.domain.service.ScoringService;
import com.studysync.domain.service.StudyService;
import com.studysync.domain.service.TaskService;
import com.studysync.integration.drive.GoogleDriveService;
import com.studysync.presentation.ui.components.ProfileViewPanel;
import com.studysync.presentation.ui.components.StudyPlannerPanel;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PhaseTwoShellLifecycleTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 4, 15);

    private TaskService taskService;
    private CategoryService categoryService;
    private StudyService studyService;
    private DateTimeService dateTimeService;
    private ScoringService scoringService;
    private GoogleDriveService driveService;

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

    @BeforeEach
    void setUp() {
        taskService = mock(TaskService.class);
        categoryService = mock(CategoryService.class);
        studyService = mock(StudyService.class);
        dateTimeService = mock(DateTimeService.class);
        scoringService = mock(ScoringService.class);
        driveService = mock(GoogleDriveService.class);

        when(dateTimeService.getCurrentDate()).thenReturn(TODAY);
        when(taskService.getTasks()).thenReturn(List.of());
        when(taskService.getActiveTasks()).thenReturn(List.of());
        when(taskService.getMissedRecurringOccurrences(any())).thenReturn(List.of());
        when(categoryService.getCategories()).thenReturn(List.of());
        when(studyService.getOffDays(any(), any())).thenReturn(Map.of());
        when(studyService.getGoalsInRange(any(), any())).thenReturn(List.of());
        when(studyService.getGoalsForDate(any())).thenReturn(List.of());
        when(studyService.getAllGoalsForDate(any())).thenReturn(List.of());
        when(studyService.getSessionsForDate(any())).thenReturn(List.of());
        when(studyService.getDailyReflectionForDate(any())).thenReturn(Optional.empty());
        when(studyService.getAllDailyReflections()).thenReturn(List.of());
        when(studyService.getTaskIdsWithPlannedGoals()).thenReturn(Set.of());
        when(studyService.getActiveSession()).thenReturn(Optional.empty());
        when(studyService.getStudyGoals()).thenReturn(List.of());
        when(studyService.getUnlinkedDelayedGoalsForReplanning()).thenReturn(List.of());
        when(studyService.processAllDelayedGoals()).thenReturn(new StudyService.GoalDelayProcessingResult(0));
        when(scoringService.scoreByDate(any(), any(), any())).thenReturn(Map.of());
        when(scoringService.loadProfileSnapshot(anyInt())).thenReturn(
                new ScoringService.ProfileSnapshot(ScoreBreakdown.empty(30), 0, Map.of()));
        when(driveService.isIntegrationEnabled()).thenReturn(false);
        when(driveService.checkSyncStatus()).thenReturn(GoogleDriveService.SyncStatus.DISABLED);
        doAnswer(invocation -> {
            invocation.getArgument(0, Runnable.class).run();
            return null;
        }).when(driveService).runStartupMaintenanceWithoutDirtyTracking(any());
    }

    @Test
    void activeSessionHeaderPillLiveNoteAutosaveAndThreeWayCloseLifecycle() throws Exception {
        StudySession activeSession = new StudySession();
        activeSession.setId("sess-active");
        activeSession.setDate(TODAY);
        activeSession.setStartTime(LocalDateTime.now().minusMinutes(12));
        activeSession.setActive(true);
        activeSession.setSessionText("Initial notes");
        when(studyService.getActiveSession()).thenReturn(Optional.of(activeSession));
        doAnswer(invocation -> {
            activeSession.setActive(false);
            activeSession.setCompleted(true);
            when(studyService.getActiveSession()).thenReturn(Optional.empty());
            return null;
        }).when(studyService).endStudySession(eq(activeSession), any());

        StudySyncUI ui = new StudySyncUI(taskService, categoryService, studyService,
                dateTimeService, scoringService, driveService, UiExecutor.direct());
        Stage[] stageHolder = new Stage[1];
        try {
            onFx(() -> {
                try (var goals = mockStatic(StudyGoal.class); var tasks = mockStatic(Task.class)) {
                    goals.when(StudyGoal::findDelayedAndNotReplanned).thenReturn(List.of());
                    goals.when(() -> StudyGoal.findById(any())).thenReturn(Optional.empty());
                    tasks.when(() -> Task.findById(any())).thenReturn(Optional.empty());

                    stageHolder[0] = new Stage();
                    ui.start(stageHolder[0], null);

                    // Persistent active-session pill is visible even while Calendar is selected.
                    HBox pill = (HBox) ReflectionTestUtils.getField(ui, "activeSessionPill");
                    Button jumpBtn = (Button) ReflectionTestUtils.getField(ui, "activeSessionJumpBtn");
                    assertNotNull(pill);
                    assertNotNull(jumpBtn);
                    assertTrue(pill.isVisible(), "Active session pill should show across tabs");
                    assertTrue(jumpBtn.getText().contains("12m") || jumpBtn.getText().contains("13m"),
                            jumpBtn.getText());

                    // Clicking the pill jumps to Study Planner and opens live notes.
                    jumpBtn.fire();
                    TabPane tabPane = (TabPane) ReflectionTestUtils.getField(ui, "tabPane");
                    assertEquals("Study Planner", tabPane.getSelectionModel().getSelectedItem().getText());

                    // Editing live session notes and flushing persists them.
                    StudyPlannerPanel planner = (StudyPlannerPanel) ((Map<?, ?>) ReflectionTestUtils.getField(ui, "panelMap"))
                            .get(tabPane.getSelectionModel().getSelectedItem());
                    TextArea liveNotes = (TextArea) ReflectionTestUtils.getField(planner, "sessionTextArea");
                    assertEquals("Initial notes", liveNotes.getText());
                    liveNotes.setText("Updated live session notes");

                    // 1) Close -> Cancel stays open and does not exit.
                    AtomicInteger exitCount = new AtomicInteger();
                    ui.handleWindowClose(exitCount::incrementAndGet, () -> StudySyncUI.ActiveSessionCloseChoice.CANCEL);
                    assertEquals(0, exitCount.get());

                    // 2) Close -> Keep Running & Exit flushes live notes and continues to exit.
                    ui.handleWindowClose(exitCount::incrementAndGet, () -> StudySyncUI.ActiveSessionCloseChoice.KEEP_RUNNING);
                    assertEquals(1, exitCount.get());
                    verify(studyService).saveActiveSessionText(activeSession, "Updated live session notes");

                    // 3) Close -> Stop & Finish opens End Session modal; Cancel keeps open, OK finishes and exits.
                    ui.handleWindowClose(exitCount::incrementAndGet, () -> StudySyncUI.ActiveSessionCloseChoice.STOP_AND_FINISH);
                    assertTrue(ui.getModalManager().isOpen());
                    button(ui.getModalManager().topContent(), "Cancel").fire();
                    assertFalse(ui.getModalManager().isOpen());
                    assertEquals(1, exitCount.get());

                    ui.handleWindowClose(exitCount::incrementAndGet, () -> StudySyncUI.ActiveSessionCloseChoice.STOP_AND_FINISH);
                    assertTrue(ui.getModalManager().isOpen());
                    button(ui.getModalManager().topContent(), "OK").fire();
                    assertFalse(ui.getModalManager().isOpen());
                    assertEquals(2, exitCount.get());
                    assertFalse(pill.isVisible(), "Header pill must hide once session is ended");
                    verify(studyService).endStudySession(eq(activeSession), any());
                }
            });
        } finally {
            onFx(ui::stopBackgroundTimers);
            if (stageHolder[0] != null) {
                onFx(stageHolder[0]::close);
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void globalShortcutsThemeToggleAndPersistedTabOrderWorkWithoutDirtyingDrive(@TempDir Path tempDir) throws Exception {
        Path prefsPath = tempDir.resolve("ui.properties");
        UiPreferences prefs = new UiPreferences(prefsPath);
        prefs.setTabOrder(List.of(UiPreferences.TAB_TASKS, UiPreferences.TAB_DIARY,
                UiPreferences.TAB_CALENDAR, UiPreferences.TAB_PLANNER));
        ThemeManager themeManager = new ThemeManager(prefs);

        StudySyncUI ui = new StudySyncUI(taskService, categoryService, studyService,
                dateTimeService, scoringService, driveService, UiExecutor.direct(), prefs, themeManager);
        Stage[] stageHolder = new Stage[1];
        Stage[] profileStageHolder = new Stage[1];
        try {
            onFx(() -> {
                stageHolder[0] = new Stage();
                ui.start(stageHolder[0], null);
                Scene scene = stageHolder[0].getScene();
                TabPane tabPane = (TabPane) ReflectionTestUtils.getField(ui, "tabPane");
                assertNotNull(tabPane);

                // Custom persisted tab order was restored.
                assertEquals(List.of("Tasks", "Reflection Diary", "Calendar View", "Study Planner"),
                        tabPane.getTabs().stream().map(Tab::getText).toList());
                assertEquals("Tasks", tabPane.getSelectionModel().getSelectedItem().getText());

                // Ctrl+F focuses Tasks search field.
                fireShortcut(scene, KeyCode.F);
                assertTrue(scene.getFocusOwner() instanceof TextField,
                        "Ctrl+F should focus the active tab's search input");

                // Ctrl+N opens New Task modal on Tasks tab.
                fireShortcut(scene, KeyCode.N);
                assertTrue(ui.getModalManager().isOpen(), "Ctrl+N on Tasks should open New Task modal");

                // While a modal is open, global Ctrl+2 must be suppressed.
                fireShortcut(scene, KeyCode.DIGIT2);
                assertEquals("Tasks", tabPane.getSelectionModel().getSelectedItem().getText());

                // Esc closes the modal, then Ctrl+2 switches to visual tab #2 (Reflection Diary).
                ui.getModalManager().cancelTop();
                assertFalse(ui.getModalManager().isOpen());
                fireShortcut(scene, KeyCode.DIGIT2);
                assertEquals("Reflection Diary", tabPane.getSelectionModel().getSelectedItem().getText());

                // Ctrl+P opens the singleton Profile window and syncs theme selector with header toggle.
                fireShortcut(scene, KeyCode.P);
                profileStageHolder[0] = (Stage) ReflectionTestUtils.getField(ui, "profileStage");
                assertNotNull(profileStageHolder[0]);
                assertTrue(profileStageHolder[0].isShowing());

                Button themeToggle = (Button) ReflectionTestUtils.getField(ui, "themeToggleButton");
                assertNotNull(themeToggle);
                // SYSTEM -> LIGHT -> DARK
                themeToggle.fire();
                assertEquals(UiPreferences.ThemeMode.LIGHT, themeManager.getThemeMode());
                themeToggle.fire();
                assertEquals(UiPreferences.ThemeMode.DARK, themeManager.getThemeMode());
                assertTrue(scene.getRoot().getStyleClass().contains(ThemeManager.CLASS_DARK));
                assertTrue(profileStageHolder[0].getScene().getRoot().getStyleClass().contains(ThemeManager.CLASS_DARK));

                ProfileViewPanel profilePanel = (ProfileViewPanel) ReflectionTestUtils.getField(ui, "profilePanel");
                ComboBox<UiPreferences.ThemeMode> selector = findThemeCombo(profilePanel);
                assertNotNull(selector);
                assertEquals(UiPreferences.ThemeMode.DARK, selector.getValue());

                // Switching from Profile selector updates header toggle & persisted file too.
                selector.setValue(UiPreferences.ThemeMode.LIGHT);
                assertEquals(UiPreferences.ThemeMode.LIGHT, themeManager.getThemeMode());
                assertEquals("Light", themeToggle.getText());
                assertEquals(UiPreferences.ThemeMode.LIGHT, new UiPreferences(prefsPath).getThemeMode());

                // Persisting window state and theme never marks H2/Drive dirty.
                ui.saveWindowState(stageHolder[0]);
                verify(driveService, never()).markLocalDbDirty();
                verify(driveService, never()).scheduleLocalCheckpoint(any());
            });
        } finally {
            onFx(ui::stopBackgroundTimers);
            if (profileStageHolder[0] != null) {
                onFx(profileStageHolder[0]::close);
            }
            if (stageHolder[0] != null) {
                onFx(stageHolder[0]::close);
            }
        }
    }

    private static void fireShortcut(Scene scene, KeyCode code) {
        KeyEvent event = new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code,
                false, true, false, false);
        Node target = scene.getFocusOwner() != null ? scene.getFocusOwner() : scene.getRoot();
        target.fireEvent(event);
    }

    private static Button button(Node root, String text) {
        return findNodes(root, Button.class).stream()
                .filter(b -> text.equals(b.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Button not found: " + text));
    }

    @SuppressWarnings("unchecked")
    private static ComboBox<UiPreferences.ThemeMode> findThemeCombo(Node root) {
        return findNodes(root, ComboBox.class).stream()
                .filter(cb -> !cb.getItems().isEmpty() && cb.getItems().getFirst() instanceof UiPreferences.ThemeMode)
                .map(cb -> (ComboBox<UiPreferences.ThemeMode>) cb)
                .findFirst()
                .orElse(null);
    }

    private static <T extends Node> List<T> findNodes(Node node, Class<T> type) {
        List<T> found = new ArrayList<>();
        if (type.isInstance(node)) {
            found.add(type.cast(node));
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                found.addAll(findNodes(child, type));
            }
        }
        return found;
    }

    private static void onFx(Runnable action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(action, null);
        Platform.runLater(task);
        task.get(10, TimeUnit.SECONDS);
    }
}
