package com.studysync.presentation.ui.components;

import com.studysync.domain.entity.DailyReflection;
import com.studysync.domain.entity.StudyGoal;
import com.studysync.domain.entity.StudySession;
import com.studysync.domain.entity.Task;
import com.studysync.domain.entity.TaskReschedule;
import com.studysync.domain.service.CategoryService;
import com.studysync.domain.service.DateTimeService;
import com.studysync.domain.service.ScoreBreakdown;
import com.studysync.domain.service.ScoringService;
import com.studysync.domain.service.StudyService;
import com.studysync.domain.service.StudySessionEnd;
import com.studysync.domain.service.TaskService;
import com.studysync.domain.valueobject.TaskCategory;
import com.studysync.domain.valueobject.TaskPriority;
import com.studysync.domain.valueobject.TaskStatus;
import com.studysync.integration.drive.GoogleDriveService;
import com.studysync.presentation.ui.AppNavigator;
import com.studysync.presentation.ui.ModalManager;
import com.studysync.presentation.ui.ThemeManager;
import com.studysync.presentation.ui.ToastHost;
import com.studysync.presentation.ui.UiExecutor;
import com.studysync.presentation.ui.UiPreferences;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.StackPane;
import javafx.scene.text.TextAlignment;
import javafx.scene.text.TextFlow;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Regression tests for the cross-model audit fixes across Planner, Calendar,
 * Diary, Tasks, Profile, MarkdownView, and ModalManager.
 */
class AuditFixesRegressionTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 4, 15);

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
    void retryDialogWithRealModalManagerHandlesRetryEditNewGoalAndDoneWithoutCrash() throws Exception {
        StudyService studyService = mock(StudyService.class);
        TaskService taskService = mock(TaskService.class);
        DateTimeService dateTimeService = mock(DateTimeService.class);
        when(dateTimeService.getCurrentDate()).thenReturn(TODAY);

        Task task = new Task("t-1", "Algorithms", "", "Study", new TaskPriority(3),
                TODAY.plusDays(2), TaskStatus.OPEN, 0);
        StudyGoal g1 = new StudyGoal("g-1", TODAY.minusDays(1), "Solve graph set", false, null, 1, true, 0, task.getId());
        g1.setFailed(true);
        ReflectionTestUtils.setField(g1, "attemptOutcome", StudyGoal.AttemptOutcome.MISSED);
        StudyGoal g2 = new StudyGoal("g-2", TODAY.minusDays(1), "Write proofs", false, null, 1, true, 0, task.getId());
        g2.setFailed(true);
        ReflectionTestUtils.setField(g2, "attemptOutcome", StudyGoal.AttemptOutcome.MISSED);

        List<StudyGoal> retries = new ArrayList<>(List.of(g1, g2));
        when(taskService.getTasks()).thenReturn(List.of(task));
        when(taskService.getActiveTasks()).thenReturn(List.of(task));
        when(taskService.getMissedRecurringOccurrences(any())).thenReturn(List.of());
        when(studyService.getAllGoalsForDate(any())).thenReturn(List.of());
        when(studyService.getSessionsForDate(any())).thenReturn(List.of());
        when(studyService.getActiveSession()).thenReturn(Optional.empty());
        when(studyService.getUnlinkedDelayedGoalsForReplanning()).thenReturn(List.of());
        when(studyService.getDailyReflectionForDate(any())).thenReturn(Optional.empty());
        when(studyService.replanGoalForToday(eq(g1.getId()), any())).thenAnswer(inv -> {
            retries.remove(g1);
            return true;
        });

        onFx(() -> {
            try (MockedStatic<StudyGoal> goalStatic = mockStatic(StudyGoal.class)) {
                goalStatic.when(StudyGoal::findDelayedAndNotReplanned).thenAnswer(inv -> List.copyOf(retries));
                goalStatic.when(() -> StudyGoal.findById(g2.getId())).thenReturn(Optional.of(g2));
                goalStatic.when(() -> StudyGoal.parseCriteria(any())).thenCallRealMethod();

                BorderPane background = new BorderPane();
                StackPane overlay = new StackPane();
                ModalManager modalManager = new ModalManager(overlay, background);

                StudyPlannerPanel panel = new StudyPlannerPanel(
                        studyService, dateTimeService, taskService,
                        modalManager::show, modalManager::closeTop,
                        modalManager, null, null, UiPreferences.inMemory(), AppNavigator.noOp(), true);
                background.setCenter(panel);
                Scene scene = new Scene(new StackPane(background, overlay), 1000, 700);
                modalManager.attachToScene(scene);

                Node tile = nodes(panel).stream()
                        .filter(n -> n.getStyleClass().contains("cal-plan-item"))
                        .findFirst().orElseThrow();
                tile.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));

                assertEquals(1, modalManager.depth());
                assertTrue(background.isDisabled());

                // 1) Plan retry today updates RetryDialog in place without duplicate-child crash
                button(modalManager.topContent(), "Plan retry today").fire();
                assertEquals(1, modalManager.depth());
                assertTrue(labelTexts(modalManager.topContent()).contains("Planned \u201CSolve graph set\u201D for today."));

                // 2) Edit -> Cancel pops child modal cleanly back to RetryDialog
                button(modalManager.topContent(), "Edit").fire();
                assertEquals(2, modalManager.depth());
                button(modalManager.topContent(), "Cancel").fire();
                assertEquals(1, modalManager.depth());
                assertTrue(labelTexts(modalManager.topContent()).contains("Plan retry: Algorithms"));

                // 3) Edit -> Save pops child modal and shows notice on RetryDialog
                button(modalManager.topContent(), "Edit").fire();
                assertEquals(2, modalManager.depth());
                button(modalManager.topContent(), "Save").fire();
                assertEquals(1, modalManager.depth());
                assertTrue(labelTexts(modalManager.topContent()).contains("Goal saved."));

                // 4) + New goal -> Add Goal pops child modal cleanly back to RetryDialog
                button(modalManager.topContent(), "+ New goal").fire();
                assertEquals(2, modalManager.depth());
                TextArea desc = nodes(modalManager.topContent()).stream()
                        .filter(TextArea.class::isInstance).map(TextArea.class::cast)
                        .findFirst().orElseThrow();
                desc.setText("Review DP");
                button(modalManager.topContent(), "Add Goal").fire();
                assertEquals(1, modalManager.depth());
                assertTrue(labelTexts(modalManager.topContent()).contains("Added a new goal."));

                // 5) Done closes RetryDialog and re-enables main UI
                button(modalManager.topContent(), "Done").fire();
                assertEquals(0, modalManager.depth());
                assertFalse(background.isDisabled());
            }
        });
    }

    @Test
    void calendarFailedPeriodLoadKeepsPreviousHeadingAndDayTaskLineOpensOnEnter() throws Exception {
        StudyService studyService = mock(StudyService.class);
        TaskService taskService = mock(TaskService.class);
        ScoringService scoringService = mock(ScoringService.class);
        DateTimeService dateTimeService = mock(DateTimeService.class);
        when(dateTimeService.getCurrentDate()).thenReturn(TODAY);

        Task dueToday = new Task("task-cal", "Read paper", "", "Research", new TaskPriority(3),
                TODAY, TaskStatus.OPEN, 0);
        when(taskService.getTasks()).thenReturn(List.of(dueToday));
        when(studyService.getOffDays(any(), any())).thenReturn(Map.of());
        when(studyService.getGoalsInRange(any(), any())).thenReturn(List.of());
        when(studyService.getTaskIdsWithPlannedGoals()).thenReturn(Set.of());
        when(studyService.getSessionsInRange(any(), any())).thenReturn(Map.of(TODAY, List.of()));
        when(studyService.getDailyReflectionForDate(any())).thenReturn(Optional.empty());
        when(scoringService.scoreByDate(any(), any(), any())).thenReturn(Map.of());

        AtomicReference<String> openedTask = new AtomicReference<>();
        AppNavigator navigator = new AppNavigator(openedTask::set, null, null, null);
        ToastHost toastHost = new ToastHost();

        CalendarViewPanel[] panelHolder = new CalendarViewPanel[1];
        onFx(() -> {
            panelHolder[0] = new CalendarViewPanel(
                    studyService, taskService, scoringService, dateTimeService,
                    UiExecutor.direct(), null, toastHost, UiPreferences.inMemory(), navigator, true);
        });
        // Drain Platform.runLater from initial async range load
        onFx(() -> {
            CalendarViewPanel panel = panelHolder[0];
            Label periodLabel = (Label) ReflectionTestUtils.getField(panel, "periodLabel");
            assertNotNull(periodLabel);
            assertEquals("April 2026", periodLabel.getText());

            // DayTaskLine is keyboard-focusable and activates on Enter
            CalendarViewPanel.DayTaskLine line = nodes(panel).stream()
                    .filter(CalendarViewPanel.DayTaskLine.class::isInstance)
                    .map(CalendarViewPanel.DayTaskLine.class::cast)
                    .findFirst().orElseThrow();
            assertTrue(line.isFocusTraversable(), "Clickable DayTaskLine must be keyboard focusable");
            line.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
            assertEquals(dueToday.getId(), openedTask.get());

            // Fail next month load: periodLabel must remain "April 2026" and surface error toast
            when(taskService.getTasks()).thenThrow(new IllegalStateException("db unavailable"))
                    .thenReturn(List.of(dueToday));
            Button nextBtn = nodes(panel).stream()
                    .filter(Button.class::isInstance).map(Button.class::cast)
                    .filter(b -> "Next period".equals(b.getAccessibleText()))
                    .findFirst().orElseThrow();
            nextBtn.fire();
        });
        // Drain Platform.runLater from failed next-period load
        onFx(() -> {
            Label periodLabel = (Label) ReflectionTestUtils.getField(panelHolder[0], "periodLabel");
            assertEquals("April 2026", periodLabel.getText(),
                    "Failed period navigation must not update periodLabel to the unloaded month");
            assertFalse(toastHost.getChildren().isEmpty(), "Failed calendar load must show error toast");
            ReflectionTestUtils.invokeMethod(panelHolder[0], "shift", 1);
        });
        onFx(() -> {
            Label periodLabel = (Label) ReflectionTestUtils.getField(panelHolder[0], "periodLabel");
            assertEquals("May 2026", periodLabel.getText(), "Retry must not skip the failed month");
        });
    }

    @Test
    void failedWeekRequestRestoresMonthToggleAndIgnoresStaleNavigation() throws Exception {
        TaskService tasks = mock(TaskService.class);
        DateTimeService dates = mock(DateTimeService.class);
        when(dates.getCurrentDate()).thenReturn(TODAY);
        when(tasks.getTasks()).thenReturn(List.of()).thenThrow(new IllegalStateException("offline"))
                .thenReturn(List.of());
        List<Runnable> jobs = new ArrayList<>();
        CalendarViewPanel[] holder = new CalendarViewPanel[1];
        onFx(() -> holder[0] = new CalendarViewPanel(mock(StudyService.class), tasks, mock(ScoringService.class),
                dates, jobs::add, null, new ToastHost(), UiPreferences.inMemory(), true));
        jobs.removeFirst().run();
        onFx(() -> {
            ReflectionTestUtils.invokeMethod(holder[0], "shift", 1);
            nodes(holder[0]).stream().filter(n -> n instanceof ToggleButton b && "Week".equals(b.getText()))
                    .map(ToggleButton.class::cast).findFirst().orElseThrow().fire();
        });
        jobs.removeLast().run();
        jobs.removeFirst().run();
        onFx(() -> {
            ToggleButton month = nodes(holder[0]).stream()
                    .filter(n -> n instanceof ToggleButton b && "Month".equals(b.getText()))
                    .map(ToggleButton.class::cast).findFirst().orElseThrow();
            assertTrue(month.isSelected());
            assertTrue(labelTexts(holder[0]).contains("April 2026"));
        });
    }

    @Test
    void diaryReadModeClearsSelectionExportAllUsesFreshEntriesAndDoesNotClobberDirtyStatus(@TempDir Path tempDir) throws Exception {
        StudyService studyService = mock(StudyService.class);
        DateTimeService dateTimeService = mock(DateTimeService.class);
        when(dateTimeService.getCurrentDate()).thenReturn(TODAY);

        DailyReflection r1 = new DailyReflection();
        r1.setId("r1");
        r1.setDate(TODAY);
        r1.setReflectionText("Learned **Rust** lifetimes");
        DailyReflection r2 = new DailyReflection();
        r2.setId("r2");
        r2.setDate(TODAY.minusDays(1));
        r2.setReflectionText("Practiced JavaFX CSS");
        when(studyService.getDailyReflectionForDate(TODAY)).thenReturn(Optional.of(r1));
        when(studyService.getAllDailyReflections()).thenAnswer(invocation -> {
            assertFalse(Platform.isFxApplicationThread(), "Export must load reflections off the FX thread");
            return List.of(r1, r2);
        });

        // Deferred executor: reloadEntriesAsync never completes during initial setup, simulating stale matches
        List<Runnable> deferredJobs = new ArrayList<>();
        Executor deferred = deferredJobs::add;
        ToastHost toastHost = new ToastHost();

        Label[] statusHolder = new Label[1];
        ReflectionDiaryPanel[] panelHolder = new ReflectionDiaryPanel[1];
        AtomicReference<CompletableFuture<List<DailyReflection>>> pending = new AtomicReference<>();
        onFx(() -> {
            ReflectionDiaryPanel panel = new ReflectionDiaryPanel(
                    studyService, dateTimeService, null, deferred, null, toastHost, AppNavigator.noOp(), true);
            panelHolder[0] = panel;

            // Switch to Read mode: feedList must have .diary-feed-list and NO selected row
            ListView<?> feedList = (ListView<?>) ReflectionTestUtils.getField(panel, "feedList");
            assertNotNull(feedList);
            assertTrue(feedList.getStyleClass().contains("diary-feed-list"));

            ToggleButton readToggle = (ToggleButton) ReflectionTestUtils.getField(panel, "readToggle");
            readToggle.setSelected(true);
            assertEquals(-1, feedList.getSelectionModel().getSelectedIndex(),
                    "Switching Diary to Read mode must scroll without selecting a row");

            // Even while async matches is still empty, resolveExportableEntries() returns fresh filtered rows
            TextField searchField = (TextField) ReflectionTestUtils.getField(panel, "searchField");
            searchField.setText("Rust");
            pending.set(panel.resolveExportableEntries());
            assertFalse(pending.get().isDone());
            verify(studyService, never()).getAllDailyReflections();
            searchField.setText("CSS");
        });
        deferredJobs.removeLast().run();
        List<DailyReflection> exportable = pending.get().get(5, TimeUnit.SECONDS);
        assertEquals(List.of(r1), exportable, "Use the filter captured when export started");

        onFx(() -> {
            ReflectionDiaryPanel panel = panelHolder[0];
            // Dirty editor status must not be overwritten when an async export completes
            ToggleButton writeToggle = (ToggleButton) ReflectionTestUtils.getField(panel, "writeToggle");
            writeToggle.setSelected(true);
            TextArea editor = (TextArea) ReflectionTestUtils.getField(panel, "editor");
            Label status = (Label) ReflectionTestUtils.getField(panel, "status");
            statusHolder[0] = status;

            panel.exportAllToFolder(exportable, tempDir);
            editor.setText("Modified draft after export started");
            assertEquals("Unsaved…", status.getText());
        });
        deferredJobs.forEach(Runnable::run);

        // Verify FX callbacks settled cleanly without clobbering dirty status
        onFx(() -> {
            assertEquals("Unsaved…", statusHolder[0].getText(),
                    "Async export completion must not overwrite dirty editor status");
            assertFalse(toastHost.getChildren().isEmpty(), "Async export must still report via ToastHost");
        });
    }

    @Test
    void failedDiaryExportQueryReportsErrorAndEnablesRetry() throws Exception {
        StudyService service = mock(StudyService.class);
        when(service.getAllDailyReflections()).thenThrow(new IllegalStateException("offline"));
        DateTimeService dates = mock(DateTimeService.class);
        when(dates.getCurrentDate()).thenReturn(TODAY);
        List<Runnable> jobs = new ArrayList<>();
        MenuItem[] export = new MenuItem[1];
        ReflectionDiaryPanel[] holder = new ReflectionDiaryPanel[1];
        onFx(() -> {
            holder[0] = new ReflectionDiaryPanel(service, dates, null, jobs::add, false);
            export[0] = nodes(holder[0]).stream().filter(MenuButton.class::isInstance)
                    .map(MenuButton.class::cast).flatMap(menu -> menu.getItems().stream())
                    .filter(item -> item.getText().startsWith("All shown")).findFirst().orElseThrow();
            export[0].fire();
            assertTrue(export[0].isDisable());
            verify(service, never()).getAllDailyReflections();
        });
        jobs.removeFirst().run();
        onFx(() -> {
            assertFalse(export[0].isDisable());
            assertTrue(labelTexts(holder[0]).contains("Export failed: offline"));
        });
    }

    @Test
    void plannerMidnightRolloverKeepsDraftOnFlushFailureAndFocusSliderSnapsToIntegers() throws Exception {
        StudyService studyService = mock(StudyService.class);
        TaskService taskService = mock(TaskService.class);
        DateTimeService dateTimeService = mock(DateTimeService.class);
        when(dateTimeService.getCurrentDate()).thenReturn(TODAY);

        AtomicReference<Consumer<LocalDate>> dateListener = new AtomicReference<>();
        doAnswer(inv -> {
            dateListener.set(inv.getArgument(0));
            return null;
        }).when(dateTimeService).addDateChangeListener(any());

        StudySession activeSession = new StudySession();
        activeSession.setId("sess-1");
        activeSession.setDate(TODAY);
        activeSession.setStartTime(LocalDateTime.now().minusMinutes(10));
        activeSession.setActive(true);

        when(taskService.getTasks()).thenReturn(List.of());
        when(taskService.getActiveTasks()).thenReturn(List.of());
        when(taskService.getMissedRecurringOccurrences(any())).thenReturn(List.of());
        when(studyService.getAllGoalsForDate(any())).thenReturn(List.of());
        when(studyService.getSessionsForDate(any())).thenReturn(List.of());
        when(studyService.getActiveSession()).thenReturn(Optional.of(activeSession));
        when(studyService.getUnlinkedDelayedGoalsForReplanning()).thenReturn(List.of());
        when(studyService.getDailyReflectionForDate(any())).thenReturn(Optional.empty());
        doThrow(new IllegalStateException("disk full"))
                .when(studyService).saveReflectionText(eq(TODAY), anyString());

        try (MockedStatic<StudyGoal> goalStatic = mockStatic(StudyGoal.class)) {
            goalStatic.when(StudyGoal::findDelayedAndNotReplanned).thenReturn(List.of());

            onFx(() -> {
                BorderPane background = new BorderPane();
                StackPane overlay = new StackPane();
                ModalManager modalManager = new ModalManager(overlay, background);

                StudyPlannerPanel panel = new StudyPlannerPanel(
                        studyService, dateTimeService, taskService,
                        modalManager::show, modalManager::closeTop,
                        modalManager, null, null, UiPreferences.inMemory(), AppNavigator.noOp(), true);

                // 1) Midnight rollover with failed reflection flush preserves draft and date
                TextArea reflectionArea = (TextArea) ReflectionTestUtils.getField(panel, "reflectionArea");
                reflectionArea.setText("Important unsaved note");
                assertNotNull(dateListener.get());
                dateListener.get().accept(TODAY.plusDays(1));

                assertEquals(TODAY, ReflectionTestUtils.getField(panel, "displayDate"),
                        "Failed flush at midnight must not advance displayDate");
                assertEquals("Important unsaved note", reflectionArea.getText());

                // 2) End-session focus slider has 0 minor ticks and rounds rather than truncates
                panel.openEndSessionModal(null, null);
                assertTrue(modalManager.isOpen());
                Slider focusSlider = nodes(modalManager.topContent()).stream()
                        .filter(Slider.class::isInstance).map(Slider.class::cast)
                        .findFirst().orElseThrow();
                assertEquals(0, focusSlider.getMinorTickCount(),
                        "Focus slider must snap strictly to integer 1..5 ticks");
                focusSlider.setValue(3.7);
                button(modalManager.topContent(), "OK").fire();

                ArgumentCaptor<StudySessionEnd> endCaptor = ArgumentCaptor.forClass(StudySessionEnd.class);
                verify(studyService).endStudySession(eq(activeSession), endCaptor.capture());
                assertEquals(4, endCaptor.getValue().getFocusLevel());

                panel.stopBackgroundTimers();
            });
        }
    }

    @ParameterizedTest
    @NullAndEmptySource
    void taskFormAllowsCompletingAnUnchangedOneOffSchedule(String storedPattern) throws Exception {
        checkTaskFormCompletion(storedPattern, false);
    }

    @Test
    void taskFormRefusesRecurrenceChangeAlongsideCompletion() throws Exception {
        checkTaskFormCompletion(null, true);
    }

    private void checkTaskFormCompletion(String storedPattern, boolean changeRecurrence) throws Exception {
        TaskService taskService = mock(TaskService.class);
        CategoryService categoryService = mock(CategoryService.class);
        StudyService studyService = mock(StudyService.class);
        DateTimeService dateTimeService = mock(DateTimeService.class);
        when(dateTimeService.getCurrentDate()).thenReturn(TODAY);

        TaskCategory cat = new TaskCategory("Study");
        Task existing = new Task("t-edit", "Write thesis", "", "Study", new TaskPriority(3),
                TODAY.plusDays(5), TaskStatus.OPEN, 0, storedPattern);
        when(taskService.previewTaskCompletion(existing)).thenReturn(new TaskService.CompletionPreview(0, 0));
        when(studyService.previewPendingGoalsForCompletion(existing))
                .thenReturn(new StudyService.PendingTaskGoals(TODAY, null, List.of(), List.of()));
        when(categoryService.getCategories()).thenReturn(List.of(cat));
        when(taskService.getTasks()).thenReturn(List.of(existing));
        when(taskService.getTaskLinks(existing)).thenReturn(List.of());

        List<Node> modals = new ArrayList<>();
        onFx(() -> {
            try (MockedStatic<TaskReschedule> reschedules = mockStatic(TaskReschedule.class)) {
                reschedules.when(() -> TaskReschedule.findByTaskId(existing.getId())).thenReturn(List.of());
                TaskManagementPanel panel = new TaskManagementPanel(
                        taskService, categoryService, studyService, dateTimeService,
                        null, modals::add, modals::clear, null, null, UiPreferences.inMemory(), AppNavigator.noOp(), true);
                panel.selectTaskById(existing.getId());
                button(panel, "Edit").fire();
                assertEquals(1, modals.size());

                Node formModal = modals.getLast();
                @SuppressWarnings("unchecked")
                ComboBox<TaskStatus> statusCombo = nodes(formModal).stream()
                        .filter(ComboBox.class::isInstance).map(ComboBox.class::cast)
                        .filter(cb -> !cb.getItems().isEmpty() && cb.getItems().getFirst() instanceof TaskStatus)
                        .findFirst().orElseThrow();
                statusCombo.setValue(TaskStatus.COMPLETED);

                if (!changeRecurrence) {
                    button(formModal, "Save Changes").fire();
                    verify(studyService).updateAndCompleteTask(eq(existing), any(), any(),
                            eq(StudyService.PendingGoalChoice.LEAVE));
                    assertTrue(modals.isEmpty());
                    return;
                }

                CheckBox recurringCheck = nodes(formModal).stream()
                        .filter(CheckBox.class::isInstance).map(CheckBox.class::cast)
                        .filter(cb -> "Recurring task".equals(cb.getText()))
                        .findFirst().orElseThrow();
                recurringCheck.setSelected(true);
                CheckBox monBox = nodes(formModal).stream()
                        .filter(CheckBox.class::isInstance).map(CheckBox.class::cast)
                        .filter(cb -> "Mon".equals(cb.getText()))
                        .findFirst().orElseThrow();
                monBox.setSelected(true);

                button(formModal, "Save Changes").fire();

                assertTrue(labelTexts(formModal).stream().anyMatch(
                                t -> t.contains("Save parent or recurrence changes before marking this task completed")),
                        "Simultaneous recurrence + COMPLETED must show inline error, got " + labelTexts(formModal));
                verify(studyService, never()).updateAndCompleteTask(any(), any(), any(), any());
                verify(taskService, never()).updateTask(any(), any());
            }
        });
    }

    @Test
    void profileBlocksUnverifiedUploadAndLetsUserRetry() throws Exception {
        GoogleDriveService drive = mock(GoogleDriveService.class);
        when(drive.isIntegrationEnabled()).thenReturn(true);
        when(drive.isSignedIn()).thenReturn(true);
        when(drive.checkSyncStatus()).thenReturn(GoogleDriveService.SyncStatus.UP_TO_DATE,
                GoogleDriveService.SyncStatus.UNKNOWN).thenThrow(new IllegalStateException("offline"));

        ProfileViewPanel[] holder = new ProfileViewPanel[1];
        onFx(() -> {
            holder[0] = new ProfileViewPanel(mock(StudyService.class), mock(DateTimeService.class),
                    mock(ScoringService.class), drive, UiExecutor.direct());
            ReflectionTestUtils.invokeMethod(holder[0], "refreshDriveSyncState");
        });
        onFx(() -> button(holder[0], "Sync to Drive now").fire());
        onFx(() -> {
            Button retry = button(holder[0], "Sync to Drive now");
            assertFalse(retry.isDisabled());
            assertTrue(labelTexts(holder[0]).stream().anyMatch(t -> t.contains("Upload blocked")));
            retry.fire();
        });
        onFx(() -> {
            assertFalse(button(holder[0], "Sync to Drive now").isDisabled());
            assertTrue(labelTexts(holder[0]).stream().anyMatch(t -> t.contains("Upload blocked")));
            verify(drive, times(3)).checkSyncStatus();
            verify(drive, never()).uploadDatabaseSnapshot();
            holder[0].dispose();
        });
    }

    @Test
    void profileDisposeRemovesThemeListenerAndRefreshAnalyticsOnlyKeepsDriveButtonsDisabled() throws Exception {
        StudyService studyService = mock(StudyService.class);
        DateTimeService dateTimeService = mock(DateTimeService.class);
        ScoringService scoringService = mock(ScoringService.class);
        GoogleDriveService driveService = mock(GoogleDriveService.class);

        when(dateTimeService.getCurrentDate()).thenReturn(TODAY);
        when(studyService.getStudyGoals()).thenReturn(List.of());
        when(scoringService.loadProfileSnapshot(anyInt())).thenReturn(
                new ScoringService.ProfileSnapshot(ScoreBreakdown.empty(30), 0, Map.of()));
        when(driveService.isIntegrationEnabled()).thenReturn(true);
        when(driveService.isSignedIn()).thenReturn(true);
        when(driveService.getSignedInAccountEmail()).thenReturn(Optional.of("user@example.com"));
        when(driveService.checkSyncStatus()).thenReturn(GoogleDriveService.SyncStatus.CONFLICT);

        ThemeManager themeManager = new ThemeManager(UiPreferences.inMemory());

        onFx(() -> {
            ProfileViewPanel panel = new ProfileViewPanel(
                    studyService, dateTimeService, scoringService, driveService,
                    UiExecutor.direct(), themeManager, null, AppNavigator.noOp());

            panel.updateDisplay();
            verify(driveService, times(1)).checkSyncStatus();

            // Simulate an in-flight Drive action; refreshAnalyticsOnly must NOT call checkSyncStatus or re-enable buttons
            ReflectionTestUtils.setField(panel, "driveActionInFlight", true);
            ReflectionTestUtils.invokeMethod(panel, "updateDriveButtons");
            Button syncBtn = (Button) ReflectionTestUtils.getField(panel, "driveSyncButton");
            Button downloadBtn = (Button) ReflectionTestUtils.getField(panel, "driveDownloadButton");
            assertTrue(syncBtn.isDisabled());
            assertTrue(downloadBtn.isDisabled());

            panel.refreshAnalyticsOnly();
            verify(driveService, times(1)).checkSyncStatus();
            assertTrue(syncBtn.isDisabled());
            assertTrue(downloadBtn.isDisabled());

            assertNotNull(ReflectionTestUtils.getField(panel, "themeModeListener"));
            panel.dispose();
            assertNull(ReflectionTestUtils.getField(panel, "themeModeListener"),
                    "dispose() must detach themeModeProperty listener to prevent memory leaks");
        });
    }

    @Test
    void markdownViewAlignsTableColumnsAndPreservesBoldItalicLinks() throws Exception {
        onFx(() -> {
            MarkdownView view = new MarkdownView(url -> { }, false);
            view.setMarkdown("""
                    | Left | Center | Right |
                    | :--- | :---: | ---: |
                    | a | b | c |

                    ***[Docs](https://example.com)***
                    """);

            GridPane table = nodes(view).stream()
                    .filter(GridPane.class::isInstance).map(GridPane.class::cast)
                    .findFirst().orElseThrow();
            assertEquals(3, table.getColumnConstraints().size());
            for (ColumnConstraints cc : table.getColumnConstraints()) {
                assertEquals(0.0, cc.getMinWidth(), 0.001, "Table columns must have minWidth=0 to avoid overflow");
            }

            List<TextFlow> tableFlows = nodes(table).stream()
                    .filter(TextFlow.class::isInstance).map(TextFlow.class::cast)
                    .toList();
            assertEquals(6, tableFlows.size());
            assertEquals(TextAlignment.LEFT, tableFlows.get(0).getTextAlignment());
            assertEquals(TextAlignment.CENTER, tableFlows.get(1).getTextAlignment());
            assertEquals(TextAlignment.RIGHT, tableFlows.get(2).getTextAlignment());

            Hyperlink link = nodes(view).stream()
                    .filter(Hyperlink.class::isInstance).map(Hyperlink.class::cast)
                    .findFirst().orElseThrow();
            assertEquals("Docs", link.getText());
            assertTrue(link.getStyle().contains("-fx-font-weight: bold"), link.getStyle());
            assertTrue(link.getStyle().contains("-fx-font-style: italic"), link.getStyle());
        });
    }

    @Test
    void calendarDaySelectionReadsPrefetchedSessionsReflectionsAndGoalCountsWithZeroPerClickDbQueries() throws Exception {
        StudyService studyService = mock(StudyService.class);
        TaskService taskService = mock(TaskService.class);
        ScoringService scoringService = mock(ScoringService.class);
        DateTimeService dateTimeService = mock(DateTimeService.class);
        when(dateTimeService.getCurrentDate()).thenReturn(TODAY);

        LocalDate yesterday = TODAY.minusDays(1);
        StudyGoal todayGoal = new StudyGoal("g-today", TODAY, "Practice SQL", false, null, 0, false, 0, null);
        StudyGoal yesterdayGoal = new StudyGoal("g-yest", yesterday, "Read notes", true, null, 0, false, 0, null);
        DailyReflection yestReflection = new DailyReflection();
        yestReflection.setDate(yesterday);
        yestReflection.setReflectionText("Solid study day");

        when(taskService.getTasks()).thenReturn(List.of());
        when(studyService.getOffDays(any(), any())).thenReturn(Map.of());
        when(studyService.getGoalsInRange(any(), any())).thenReturn(List.of(todayGoal, yesterdayGoal));
        when(studyService.getTaskIdsWithPlannedGoals()).thenReturn(Set.of());
        when(studyService.getSessionsInRange(any(), any())).thenReturn(Map.of(TODAY, List.of(), yesterday, List.of()));
        Map<LocalDate, DailyReflection> prefetchedReflections = new java.util.LinkedHashMap<>();
        prefetchedReflections.put(TODAY, null);
        prefetchedReflections.put(yesterday, yestReflection);
        when(studyService.getDailyReflectionsInRange(any(), any())).thenReturn(prefetchedReflections);
        when(studyService.getSessionCountsByGoalIds(any())).thenReturn(Map.of("g-today", 2L, "g-yest", 1L));
        when(scoringService.scoreByDate(any(), any(), any())).thenReturn(Map.of());

        CalendarViewPanel[] holder = new CalendarViewPanel[1];
        onFx(() -> {
            holder[0] = new CalendarViewPanel(
                    studyService, taskService, scoringService, dateTimeService,
                    UiExecutor.direct(), null, null, UiPreferences.inMemory(), AppNavigator.noOp(), true);
        });
        // Drain Platform.runLater from initial async range load and select another visible day
        onFx(() -> {
            try (MockedStatic<StudySession> sessionStatic = mockStatic(StudySession.class)) {
                ReflectionTestUtils.invokeMethod(holder[0], "select", yesterday);
                ReflectionTestUtils.invokeMethod(holder[0], "select", TODAY);

                verify(studyService, never()).getSessionsForDate(any());
                verify(studyService, never()).getDailyReflectionForDate(any());
                sessionStatic.verify(() -> StudySession.countByGoalIds(any()), never());
            }
        });
    }

    private static List<Node> nodes(Node root) {
        List<Node> result = new ArrayList<>();
        if (root == null) {
            return result;
        }
        result.add(root);
        if (root instanceof TitledPane pane) {
            result.addAll(nodes(pane.getGraphic()));
            result.addAll(nodes(pane.getContent()));
        } else if (root instanceof ScrollPane scroll) {
            result.addAll(nodes(scroll.getContent()));
        } else if (root instanceof SplitPane split) {
            split.getItems().forEach(item -> result.addAll(nodes(item)));
        } else if (root instanceof TabPane tabPane) {
            tabPane.getTabs().forEach(tab -> result.addAll(nodes(tab.getContent())));
        } else if (root instanceof Parent parent) {
            parent.getChildrenUnmodifiable().forEach(child -> result.addAll(nodes(child)));
        }
        return result;
    }

    private static List<String> labelTexts(Node root) {
        return nodes(root).stream()
                .filter(Label.class::isInstance).map(Label.class::cast)
                .map(Label::getText).filter(t -> t != null && !t.isBlank())
                .toList();
    }

    private static Button button(Node root, String text) {
        return nodes(root).stream()
                .filter(Button.class::isInstance).map(Button.class::cast)
                .filter(b -> text.equals(b.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Button not found: " + text));
    }

    private static void onFx(Runnable action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(action, null);
        Platform.runLater(task);
        task.get(10, TimeUnit.SECONDS);
    }
}
