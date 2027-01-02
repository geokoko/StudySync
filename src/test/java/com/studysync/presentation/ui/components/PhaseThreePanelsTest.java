package com.studysync.presentation.ui.components;

import com.studysync.domain.entity.DailyReflection;
import com.studysync.domain.entity.StudyGoal;
import com.studysync.domain.entity.StudySession;
import com.studysync.domain.entity.Task;
import com.studysync.domain.service.CategoryService;
import com.studysync.domain.service.DateTimeService;
import com.studysync.domain.service.ScoreBreakdown;
import com.studysync.domain.service.ScoringService;
import com.studysync.domain.service.StudyService;
import com.studysync.domain.service.TaskService;
import com.studysync.domain.valueobject.TaskCategory;
import com.studysync.domain.valueobject.TaskPriority;
import com.studysync.domain.valueobject.TaskStatus;
import com.studysync.integration.drive.GoogleDriveService;
import com.studysync.presentation.ui.AppNavigator;
import com.studysync.presentation.ui.ModalManager;
import com.studysync.presentation.ui.ToastHost;
import com.studysync.presentation.ui.UiPreferences;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.chart.LineChart;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TitledPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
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
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies Phase 3 per-panel UX upgrades and audit bug fixes across Diary, Calendar,
 * Study Planner, Tasks, and Profile panels.
 */
class PhaseThreePanelsTest {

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
    void diaryReadModeScrollsAndSelectsOpenDate() throws Exception {
        StudyService studyService = mock(StudyService.class);
        DateTimeService dateTimeService = mock(DateTimeService.class);
        when(dateTimeService.getCurrentDate()).thenReturn(TODAY);

        LocalDate apr15 = TODAY;
        LocalDate apr13 = TODAY.minusDays(2);
        LocalDate apr11 = TODAY.minusDays(4);
        List<DailyReflection> entries = List.of(
                reflection(apr15, "Entry 15"),
                reflection(apr13, "Entry 13"),
                reflection(apr11, "Entry 11"));
        when(studyService.getAllDailyReflections()).thenReturn(entries);
        when(studyService.getDailyReflectionForDate(apr15)).thenReturn(Optional.of(entries.get(0)));
        when(studyService.getDailyReflectionForDate(apr13)).thenReturn(Optional.of(entries.get(1)));
        when(studyService.getDailyReflectionForDate(apr11)).thenReturn(Optional.of(entries.get(2)));

        ReflectionDiaryPanel[] holder = new ReflectionDiaryPanel[1];
        onFx(() -> {
            holder[0] = new ReflectionDiaryPanel(
                    studyService, dateTimeService, null, Runnable::run, null, null, AppNavigator.noOp(), true);
            holder[0].openDate(apr13);
        });
        // Drain Platform.runLater callback from reloadEntriesAsync()
        onFx(() -> {
            ToggleButton readToggle = (ToggleButton) ReflectionTestUtils.getField(holder[0], "readToggle");
            readToggle.setSelected(true);
            @SuppressWarnings("unchecked")
            ListView<DailyReflection> feedList =
                    (ListView<DailyReflection>) ReflectionTestUtils.getField(holder[0], "feedList");
            assertTrue(feedList.getStyleClass().contains("diary-feed-list"));
            assertEquals(-1, feedList.getSelectionModel().getSelectedIndex(),
                    "Read mode scrolls to the open date without selecting a ListCell");
        });
    }

    @Test
    void calendarSidebarSupportsInteractiveTodayGoalsLockedHistoryAndCompactSessionDetails() throws Exception {
        StudyService studyService = mock(StudyService.class);
        TaskService taskService = mock(TaskService.class);
        ScoringService scoringService = mock(ScoringService.class);
        DateTimeService dateTimeService = mock(DateTimeService.class);
        when(dateTimeService.getCurrentDate()).thenReturn(TODAY);

        Task task = new Task("t-1", "Algorithms", "", "Study", new TaskPriority(3), TODAY, TaskStatus.IN_PROGRESS, 0);
        StudyGoal pendingToday = new StudyGoal("g-1", TODAY, "Solve 3 problems", false, null, 0, false, 0, "t-1");
        pendingToday.setDoneCriteria("[ ] Problem 1\n[ ] Problem 2");
        StudyGoal achievedEarlier = new StudyGoal("g-2", TODAY.minusDays(1), "Old done goal", true, null, 0, false, 0, "t-1");

        StudySession session = new StudySession();
        session.setId("s-1");
        session.setDate(TODAY);
        session.setStartTime(LocalDateTime.of(2026, 4, 15, 9, 0));
        session.setEndTime(LocalDateTime.of(2026, 4, 15, 9, 45));
        session.setDurationMinutes(45);
        session.setFocusLevel(4);
        session.setPointsEarned(36);
        session.setCompleted(true);
        session.setTaskId("t-1");
        session.setGoalId("g-1");
        session.setSessionText("Live scratchpad: tried DP table");
        session.setNotes("End summary: finished 2 of 3");

        when(taskService.getTasks()).thenReturn(List.of(task));
        when(studyService.getOffDays(any(), any())).thenReturn(Map.of());
        when(studyService.getGoalsInRange(any(), any())).thenReturn(List.of(pendingToday, achievedEarlier));
        when(studyService.getTaskIdsWithPlannedGoals()).thenReturn(Set.of("t-1"));
        when(studyService.getSessionsForDate(TODAY)).thenReturn(List.of(session));
        when(studyService.getDailyReflectionForDate(any())).thenReturn(Optional.empty());
        when(scoringService.scoreByDate(any(), any(), any())).thenReturn(Map.of(TODAY, ScoreBreakdown.empty(1)));

        List<String> openedTasks = new ArrayList<>();
        List<LocalDate> openedPlanner = new ArrayList<>();
        List<LocalDate> openedDiary = new ArrayList<>();
        AtomicInteger mutations = new AtomicInteger();
        AppNavigator nav = new AppNavigator(openedTasks::add, openedPlanner::add, openedDiary::add, mutations::incrementAndGet);

        try (MockedStatic<StudySession> sessionStatic = mockStatic(StudySession.class);
             MockedStatic<StudyGoal> goalStatic = mockStatic(StudyGoal.class)) {
            sessionStatic.when(() -> StudySession.countByGoalIds(any())).thenReturn(Map.of("g-1", 1L));
            goalStatic.when(() -> StudyGoal.parseCriteria(any())).thenCallRealMethod();

            CalendarViewPanel[] panelHolder = new CalendarViewPanel[1];
            ModalManager[] modalHolder = new ModalManager[1];
            StackPane[] overlayHolder = new StackPane[1];

            onFx(() -> {
                BorderPane mainLayout = new BorderPane();
                StackPane overlay = new StackPane();
                ModalManager modalManager = new ModalManager(overlay, mainLayout);
                ToastHost toastHost = new ToastHost();

                CalendarViewPanel panel = new CalendarViewPanel(
                        studyService, taskService, scoringService, dateTimeService, Runnable::run,
                        modalManager, toastHost, UiPreferences.inMemory(), nav, true);
                mainLayout.setCenter(panel);
                new Scene(new StackPane(mainLayout, overlay, toastHost), 1100, 760);
                panelHolder[0] = panel;
                modalHolder[0] = modalManager;
                overlayHolder[0] = overlay;
            });

            // Drain Platform.runLater from sync executor range load
            onFx(() -> {
                CalendarViewPanel panel = panelHolder[0];
                ModalManager modalManager = modalHolder[0];
                StackPane overlay = overlayHolder[0];
                VBox dayPanel = (VBox) ReflectionTestUtils.getField(panel, "dayPanel");
                assertNotNull(dayPanel);

                // Open in Planner and Open in Diary links work
                hyperlink(dayPanel, "Open in Planner").fire();
                hyperlink(dayPanel, "Open in Diary").fire();
                assertEquals(List.of(TODAY), openedPlanner);
                assertEquals(List.of(TODAY), openedDiary);

                // Pending goal uses purple semantic token, not red, and exposes interactive checkbox + criteria
                CheckBox goalCheck = nodes(dayPanel).stream()
                        .filter(CheckBox.class::isInstance).map(CheckBox.class::cast)
                        .filter(cb -> "Achieve goal: Solve 3 problems".equals(cb.getAccessibleText()))
                        .findFirst().orElseThrow();
                goalCheck.fire();
                verify(studyService).updateStudyGoalAchievement("g-1", true, null);
                assertTrue(mutations.get() >= 1);

                CheckBox firstCriterion = nodes(dayPanel).stream()
                        .filter(CheckBox.class::isInstance).map(CheckBox.class::cast)
                        .filter(cb -> "Problem 1".equals(cb.getText()))
                        .findFirst().orElseThrow();
                assertFalse(firstCriterion.isDisabled());
                firstCriterion.fire();
                verify(studyService).setGoalCriterionDone("g-1", 0, true);

                // Clicking session Details opens compact single-view SessionDetailsModal with both texts
                button(dayPanel, "Details").fire();
                assertTrue(modalManager.isOpen());
                assertTrue(nodes(overlay).stream().noneMatch(TabPane.class::isInstance),
                        "Compact SessionDetailsModal must not use the old 4-tab TabPane");
                List<String> areaTexts = nodes(overlay).stream()
                        .filter(TextArea.class::isInstance).map(n -> ((TextArea) n).getText()).toList();
                assertTrue(areaTexts.contains("Live scratchpad: tried DP table"));
                assertTrue(areaTexts.contains("End summary: finished 2 of 3"));

                // Task link inside SessionDetailsModal deep-links to Tasks and closes modal
                hyperlink(overlay, "Task: Algorithms").fire();
                assertEquals(List.of("t-1"), openedTasks);
                assertFalse(modalManager.isOpen());

                // Earlier achieved goal stays locked (no live achievement checkbox)
                ReflectionTestUtils.invokeMethod(panel, "showDay", TODAY.minusDays(1));
                assertTrue(nodes(dayPanel).stream()
                        .filter(CheckBox.class::isInstance).map(CheckBox.class::cast)
                        .noneMatch(cb -> "Achieve goal: Old done goal".equals(cb.getAccessibleText())));
            });
        }
    }

    @Test
    void plannerUsesPersistentSplitPaneRealProgressOnAnyDateAutosavingReflectionAndSafeAddGoal() throws Exception {
        StudyService studyService = mock(StudyService.class);
        TaskService taskService = mock(TaskService.class);
        DateTimeService dateTimeService = mock(DateTimeService.class);
        when(dateTimeService.getCurrentDate()).thenReturn(TODAY);

        LocalDate yesterday = TODAY.minusDays(1);
        StudyGoal done = new StudyGoal("g-done", yesterday, "Done goal", true, null, 0, false, 0, null);
        StudyGoal missed = new StudyGoal("g-miss", yesterday, "Missed goal", false, null, 1, true, 0, null);
        StudyGoal dropped = new StudyGoal("g-drop", yesterday, "Dropped goal", false, null, 0, false, 0, null);
        ReflectionTestUtils.setField(dropped, "attemptOutcome", StudyGoal.AttemptOutcome.DROPPED);
        ReflectionTestUtils.setField(dropped, "status", StudyGoal.GoalStatus.ABANDONED);

        when(taskService.getTasks()).thenReturn(List.of());
        when(taskService.getActiveTasks()).thenReturn(List.of());
        when(taskService.getMissedRecurringOccurrences(any())).thenReturn(List.of());
        when(studyService.getAllGoalsForDate(TODAY)).thenReturn(List.of());
        when(studyService.getAllGoalsForDate(yesterday)).thenReturn(List.of(done, missed, dropped));
        when(studyService.getSessionsForDate(any())).thenReturn(List.of());
        when(studyService.getActiveSession()).thenReturn(Optional.empty());
        when(studyService.getUnlinkedDelayedGoalsForReplanning()).thenReturn(List.of());
        when(studyService.getDailyReflectionForDate(any())).thenReturn(Optional.empty());
        when(studyService.calculateDailyProgress()).thenReturn(0);

        UiPreferences prefs = UiPreferences.inMemory();
        prefs.setDividerPosition(UiPreferences.DIVIDER_PLANNER, 0.62);

        List<Node> openedModals = new ArrayList<>();
        try (MockedStatic<StudyGoal> goalStatic = mockStatic(StudyGoal.class)) {
            goalStatic.when(() -> StudyGoal.parseCriteria(any())).thenCallRealMethod();

            onFx(() -> {
                StudyPlannerPanel panel = new StudyPlannerPanel(
                        studyService, dateTimeService, taskService,
                        openedModals::add, openedModals::clear,
                        null, null, null, prefs, AppNavigator.noOp(), true);

                // SplitPane restored divider from UiPreferences; moving divider avoids live disk churn
                // and persists cleanly when saveLayoutPreferences() is called.
                SplitPane split = nodes(panel).stream()
                        .filter(SplitPane.class::isInstance).map(SplitPane.class::cast)
                        .findFirst().orElseThrow();
                assertEquals(0.62, split.getDividerPositions()[0], 0.02);
                split.setDividerPositions(0.48);
                assertEquals(0.62, prefs.getDividerPosition(UiPreferences.DIVIDER_PLANNER, 0.56), 0.02);
                panel.saveLayoutPreferences();
                assertEquals(0.48, prefs.getDividerPosition(UiPreferences.DIVIDER_PLANNER, 0.56), 0.02);

                // Autosaving reflection flushes via flushPendingChanges() without blocking modal
                TextArea reflectionArea = (TextArea) ReflectionTestUtils.getField(panel, "reflectionArea");
                reflectionArea.setText("Focused well on graphs");
                assertTrue(panel.flushPendingChanges());
                verify(studyService).saveReflectionText(TODAY, "Focused well on graphs");
                assertTrue(openedModals.isEmpty(), "Saving reflection must not open a blocking modal");

                // Real progress on a past date excludes dropped attempts (1 achieved / 2 active = 50%)
                panel.openDate(yesterday);
                Label progressLabel = (Label) ReflectionTestUtils.getField(panel, "progressLabel");
                assertEquals("Daily Progress: 50%", progressLabel.getText());

                // Add Goal from a past date defaults DatePicker to today and reuses ONE error label
                doThrow(new IllegalArgumentException("Bad goal")).when(studyService)
                        .addStudyGoal(any(), any(), any(), any());
                button(panel, "+ Add goal").fire();
                Node modal = openedModals.getLast();
                DatePicker picker = nodes(modal).stream()
                        .filter(DatePicker.class::isInstance).map(DatePicker.class::cast)
                        .findFirst().orElseThrow();
                assertEquals(TODAY, picker.getValue());

                TextArea desc = nodes(modal).stream()
                        .filter(TextArea.class::isInstance).map(TextArea.class::cast)
                        .findFirst().orElseThrow();
                desc.setText("Try invalid save");
                Button addBtn = button(modal, "Add Goal");
                addBtn.fire();
                addBtn.fire();
                long errorLabels = nodes(modal).stream()
                        .filter(Label.class::isInstance).map(Label.class::cast)
                        .filter(l -> "Bad goal".equals(l.getText())).count();
                assertEquals(1, errorLabels, "Repeated errors must reuse one managed error label");
            });
        }
    }

    @Test
    void tasksPanelSupportsLazyCollapsedSectionsQuickFiltersArrowNavCompactFormAndUnifiedCompletion() throws Exception {
        TaskService taskService = mock(TaskService.class);
        CategoryService categoryService = mock(CategoryService.class);
        StudyService studyService = mock(StudyService.class);
        DateTimeService dateTimeService = mock(DateTimeService.class);
        when(dateTimeService.getCurrentDate()).thenReturn(TODAY);

        Task overdue = new Task("t-over", "Overdue Lab", "", "Study",
                new TaskPriority(5), TODAY.minusDays(1), TaskStatus.DELAYED, 0);
        Task recurring = new Task("t-rec", "Weekly Review", "", "Study",
                new TaskPriority(3), TODAY.plusDays(4), TaskStatus.OPEN, 0, "1:1", TODAY, null);
        Task completed = new Task("t-done", "Old Completed Task", "", "Study",
                new TaskPriority(2), TODAY.minusDays(5), TaskStatus.COMPLETED, 100);

        when(taskService.getTasks()).thenReturn(List.of(overdue, recurring, completed));
        when(taskService.getTaskLinks(any())).thenReturn(List.of());
        when(categoryService.getCategories()).thenReturn(List.of(new TaskCategory("Study")));
        when(taskService.previewTaskCompletion(overdue)).thenReturn(new TaskService.CompletionPreview(0, 0));
        StudyGoal pendingGoal = new StudyGoal("g-p", TODAY, "Finish lab writeup", false, null, 0, false, 0, "t-over");
        when(studyService.previewPendingGoalsForCompletion(overdue)).thenReturn(
                new StudyService.PendingTaskGoals(TODAY, null, List.of(pendingGoal), List.of()));

        List<Node> modals = new ArrayList<>();
        try (MockedStatic<StudyGoal> goalStatic = mockStatic(StudyGoal.class)) {
            goalStatic.when(() -> StudyGoal.findByTaskId(any())).thenReturn(List.of());

            onFx(() -> {
                TaskManagementPanel panel = new TaskManagementPanel(
                        taskService, categoryService, studyService, dateTimeService, null,
                        modals::add, modals::clear, null, null, UiPreferences.inMemory(), AppNavigator.noOp(), true);

                // Collapsed Completed section defers row construction until expanded
                @SuppressWarnings("unchecked")
                Map<String, VBox> taskRows = (Map<String, VBox>) ReflectionTestUtils.getField(panel, "taskRows");
                assertTrue(taskRows.containsKey("t-over"));
                assertTrue(taskRows.containsKey("t-rec"));
                assertFalse(taskRows.containsKey("t-done"), "Collapsed Completed rows must build lazily");

                // Select listed still includes tasks in collapsed sections
                CheckBox selectListed = (CheckBox) ReflectionTestUtils.getField(panel, "selectListed");
                selectListed.fire();
                Button deleteSelected = (Button) ReflectionTestUtils.getField(panel, "deleteSelected");
                assertEquals("Delete selected (3)", deleteSelected.getText());
                selectListed.fire();

                // Expanding Completed lazily creates its row
                TitledPane completedPane = nodes(panel).stream()
                        .filter(TitledPane.class::isInstance).map(TitledPane.class::cast)
                        .filter(tp -> tp.getText().startsWith("Completed"))
                        .findFirst().orElseThrow();
                completedPane.setExpanded(true);
                assertTrue(taskRows.containsKey("t-done"));

                // Arrow key navigation moves selection down then back up
                panel.selectTaskById("t-over");
                VBox firstRow = taskRows.get("t-over");
                firstRow.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.DOWN, false, false, false, false));
                assertEquals("t-rec", ReflectionTestUtils.getField(panel, "selectedTaskId"));
                taskRows.get("t-rec").fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.UP, false, false, false, false));
                assertEquals("t-over", ReflectionTestUtils.getField(panel, "selectedTaskId"));

                // Quick filter pills filter by Overdue / Recurring
                toggleButton(panel, "Recurring").fire();
                assertTrue(taskRows.containsKey("t-rec"));
                assertFalse(taskRows.containsKey("t-over"));
                toggleButton(panel, "Overdue").fire();
                assertTrue(taskRows.containsKey("t-over"));
                assertFalse(taskRows.containsKey("t-rec"));
                toggleButton(panel, "All").fire();

                // Unified TaskCompletionFlow prompts for pending goals when clicking Done
                panel.selectTaskById("t-over");
                VBox details = (VBox) ReflectionTestUtils.getField(panel, "taskDetails");
                button(details, "Done").fire();
                assertFalse(modals.isEmpty());
                Node completionModal = modals.getLast();
                assertTrue(nodes(completionModal).stream()
                        .filter(Label.class::isInstance).map(n -> ((Label) n).getText())
                        .anyMatch(text -> text.contains("1 goal still pending:")));
                button(completionModal, "Complete task").fire();
                verify(studyService).completeTask(eq(overdue), any(), eq(StudyService.PendingGoalChoice.MARK_TODAY_DONE));
                verify(taskService, never()).updateTaskStatus(any(), any());

                // Compact task form has collapsible sections collapsed by default on new task
                modals.clear();
                panel.onNewAction();
                Node formModal = modals.getLast();
                List<TitledPane> formSections = nodes(formModal).stream()
                        .filter(TitledPane.class::isInstance).map(TitledPane.class::cast)
                        .filter(tp -> tp.getText().startsWith("Schedule")
                                || tp.getText().startsWith("Notes")
                                || tp.getText().startsWith("Links"))
                        .toList();
                assertEquals(3, formSections.size());
                assertTrue(formSections.stream().noneMatch(TitledPane::isExpanded));
            });
        }
    }

    @Test
    void profileOmitsZeroSessionDaysInFocusTrendAndSupportsCancelableOAuthSignIn() throws Exception {
        StudyService studyService = mock(StudyService.class);
        DateTimeService dateTimeService = mock(DateTimeService.class);
        ScoringService scoringService = mock(ScoringService.class);
        GoogleDriveService driveService = mock(GoogleDriveService.class);
        when(dateTimeService.getCurrentDate()).thenReturn(TODAY);

        StudySession day1 = new StudySession();
        day1.setDate(TODAY.minusDays(2));
        day1.setDurationMinutes(30);
        day1.setFocusLevel(4);
        StudySession day2 = new StudySession();
        day2.setDate(TODAY);
        day2.setDurationMinutes(60);
        day2.setFocusLevel(5);

        StudyGoal goal = new StudyGoal("g-hist", TODAY, "Tracked goal", true, null, 0, false, 0, "task-7");
        when(studyService.getStudyGoals()).thenReturn(List.of(goal));
        when(scoringService.loadProfileSnapshot(anyInt())).thenReturn(
                new ScoringService.ProfileSnapshot(ScoreBreakdown.empty(30), 2,
                        Map.of(TODAY.minusDays(2), List.of(day1), TODAY, List.of(day2))));
        when(driveService.isIntegrationEnabled()).thenReturn(true);
        when(driveService.isSignedIn()).thenReturn(false);

        CountDownLatch authStarted = new CountDownLatch(1);
        CountDownLatch releaseAuth = new CountDownLatch(1);
        when(driveService.signInWithGoogle(any())).thenAnswer(invocation -> {
            authStarted.countDown();
            releaseAuth.await(5, TimeUnit.SECONDS);
            return false;
        });

        // Separate thread only for the blocking signIn task; analytics runs synchronously.
        Executor testExecutor = runnable -> {
            Thread t = new Thread(runnable, "test-profile-worker");
            t.setDaemon(true);
            t.start();
        };

        ProfileViewPanel[] syncPanel = new ProfileViewPanel[1];
        onFx(() -> {
            syncPanel[0] = new ProfileViewPanel(
                    studyService, dateTimeService, scoringService, driveService,
                    Runnable::run, null, null, AppNavigator.noOp());
            syncPanel[0].updateDisplay();
        });
        // Drain Platform.runLater callback from updateDisplay()
        onFx(() -> {
            // Focus Trend omits the 12 zero-session days and plots only the 2 days with sessions (Y >= 1).
            VBox charts = (VBox) ReflectionTestUtils.getField(syncPanel[0], "chartsContainer");
            @SuppressWarnings("unchecked")
            LineChart<String, Number> focusChart = nodes(charts).stream()
                    .filter(LineChart.class::isInstance).map(n -> (LineChart<String, Number>) n)
                    .findFirst().orElseThrow();
            XYChart.Series<String, Number> series = focusChart.getData().getFirst();
            assertEquals(2, series.getData().size());
            assertTrue(series.getData().stream().allMatch(d -> d.getYValue().doubleValue() >= 1.0));

            // Goal history refreshed inside updateDisplay()
            Label goalCount = (Label) ReflectionTestUtils.getField(syncPanel[0], "goalHistoryCountLabel");
            assertEquals("(1 achieved, 0 missed, 0 dropped, 0 active)", goalCount.getText());
        });

        // Verify cancelable OAuth sign-in on an async executor
        ProfileViewPanel[] asyncPanel = new ProfileViewPanel[1];
        onFx(() -> {
            asyncPanel[0] = new ProfileViewPanel(
                    studyService, dateTimeService, scoringService, driveService,
                    testExecutor, null, null, AppNavigator.noOp());
            Button signIn = (Button) ReflectionTestUtils.getField(asyncPanel[0], "driveSignInButton");
            Button cancelBtn = (Button) ReflectionTestUtils.getField(asyncPanel[0], "driveCancelSignInButton");
            assertFalse(cancelBtn.isVisible());
            signIn.fire();
            assertTrue(cancelBtn.isVisible());
            assertTrue(signIn.isDisabled());
        });

        assertTrue(authStarted.await(5, TimeUnit.SECONDS));

        onFx(() -> {
            Button cancelBtn = (Button) ReflectionTestUtils.getField(asyncPanel[0], "driveCancelSignInButton");
            Button signIn = (Button) ReflectionTestUtils.getField(asyncPanel[0], "driveSignInButton");
            Label status = (Label) ReflectionTestUtils.getField(asyncPanel[0], "driveActionStatusLabel");
            cancelBtn.fire();
            verify(driveService).cancelSignIn(any());
            assertTrue(signIn.isDisabled(), "Sign-in stays disabled while the cancelled worker unwinds");
            assertEquals("Cancelling Google sign-in…", status.getText());
        });
        releaseAuth.countDown();
        Thread.sleep(150);
        onFx(() -> {
            Button cancelBtn = (Button) ReflectionTestUtils.getField(asyncPanel[0], "driveCancelSignInButton");
            Button signIn = (Button) ReflectionTestUtils.getField(asyncPanel[0], "driveSignInButton");
            Label status = (Label) ReflectionTestUtils.getField(asyncPanel[0], "driveActionStatusLabel");
            assertFalse(cancelBtn.isVisible());
            assertFalse(signIn.isDisabled());
            assertEquals("Google sign-in cancelled.", status.getText());
        });
    }

    private static DailyReflection reflection(LocalDate date, String text) {
        DailyReflection entry = new DailyReflection();
        entry.setDate(date);
        entry.setReflectionText(text);
        return entry;
    }

    private static Button button(Node root, String text) {
        return nodes(root).stream()
                .filter(Button.class::isInstance).map(Button.class::cast)
                .filter(b -> text.equals(b.getText()))
                .findFirst().orElseThrow(() -> new AssertionError("Missing button: " + text));
    }

    private static ToggleButton toggleButton(Node root, String text) {
        return nodes(root).stream()
                .filter(ToggleButton.class::isInstance).map(ToggleButton.class::cast)
                .filter(b -> text.equals(b.getText()))
                .findFirst().orElseThrow(() -> new AssertionError("Missing toggle button: " + text));
    }

    private static Hyperlink hyperlink(Node root, String text) {
        return nodes(root).stream()
                .filter(Hyperlink.class::isInstance).map(Hyperlink.class::cast)
                .filter(h -> text.equals(h.getText()))
                .findFirst().orElseThrow(() -> new AssertionError("Missing hyperlink: " + text));
    }

    private static List<Node> nodes(Node root) {
        List<Node> result = new ArrayList<>();
        if (root == null) {
            return result;
        }
        result.add(root);
        if (root instanceof TitledPane pane) {
            if (pane.getGraphic() != null) {
                result.addAll(nodes(pane.getGraphic()));
            }
            if (pane.getContent() != null) {
                result.addAll(nodes(pane.getContent()));
            }
        } else if (root instanceof ScrollPane scroll) {
            result.addAll(nodes(scroll.getContent()));
        } else if (root instanceof SplitPane split) {
            split.getItems().forEach(item -> result.addAll(nodes(item)));
        } else if (root instanceof Parent parent) {
            parent.getChildrenUnmodifiable().forEach(child -> result.addAll(nodes(child)));
        }
        return result;
    }

    private static void onFx(Runnable action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            action.run();
            return null;
        });
        Platform.runLater(task);
        task.get(10, TimeUnit.SECONDS);
    }
}
