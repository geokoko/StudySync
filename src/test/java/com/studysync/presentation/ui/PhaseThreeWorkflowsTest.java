package com.studysync.presentation.ui;

import com.studysync.domain.entity.DailyReflection;
import com.studysync.domain.entity.StudyGoal;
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
import com.studysync.presentation.ui.components.ReflectionDiaryPanel;
import com.studysync.presentation.ui.components.RefreshablePanel;
import com.studysync.presentation.ui.components.StudyPlannerPanel;
import com.studysync.presentation.ui.components.TaskManagementPanel;
import javafx.application.Platform;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies Phase 3 shell-level coordination: {@link AppNavigator} cross-tab deep links
 * ({@code openTask}, {@code openPlannerDate}, {@code openDiaryDate}) with lazy tab
 * initialization, and live refresh of an open singleton Profile window after mutations.
 */
class PhaseThreeWorkflowsTest {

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
        when(taskService.getTaskLinks(any())).thenReturn(List.of());
        when(taskService.getMissedRecurringOccurrences(any())).thenReturn(List.of());
        when(categoryService.getCategories()).thenReturn(List.of(new TaskCategory("Study")));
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
    @SuppressWarnings("unchecked")
    void appNavigatorDeepLinksAcrossLazyTabsAndLiveRefreshesOpenProfile() throws Exception {
        Task completedTask = new Task("task-done", "Archived Essay", "", "Study",
                new TaskPriority(3), TODAY.minusDays(2), TaskStatus.COMPLETED, 100);
        Task activeTask = new Task("task-open", "Linear Algebra", "", "Study",
                new TaskPriority(4), TODAY.plusDays(1), TaskStatus.OPEN, 0);
        when(taskService.getTasks()).thenReturn(List.of(activeTask, completedTask));

        LocalDate targetDiaryDate = TODAY.minusDays(3);
        DailyReflection reflection = new DailyReflection();
        reflection.setDate(targetDiaryDate);
        reflection.setReflectionText("Deep linked reflection text");
        when(studyService.getDailyReflectionForDate(targetDiaryDate)).thenReturn(Optional.of(reflection));
        when(studyService.getAllDailyReflections()).thenReturn(List.of(reflection));

        LocalDate targetPlannerDate = TODAY.plusDays(2);

        StudySyncUI ui = new StudySyncUI(
                taskService, categoryService, studyService, dateTimeService,
                scoringService, driveService, Runnable::run, UiPreferences.inMemory(), null);

        Stage[] stageHolder = new Stage[1];
        try (MockedStatic<StudyGoal> goalStatic = mockStatic(StudyGoal.class)) {
            goalStatic.when(() -> StudyGoal.findByTaskId(any())).thenReturn(List.of());

            onFx(() -> {
                stageHolder[0] = new Stage();
                ui.start(stageHolder[0], null);
            });
            onFx(() -> { });

            AppNavigator nav = ui.getAppNavigator();
            assertNotNull(nav);

            // 1. Deep-link to a task in a collapsed section while search filter would otherwise hide it.
            onFx(() -> nav.openTask("task-done"));
            onFx(() -> {
                TabPane tabPane = (TabPane) ReflectionTestUtils.getField(ui, "tabPane");
                assertEquals("Tasks", tabPane.getSelectionModel().getSelectedItem().getText());
                Map<Tab, RefreshablePanel> panelMap =
                        (Map<Tab, RefreshablePanel>) ReflectionTestUtils.getField(ui, "panelMap");
                TaskManagementPanel tasksPanel = (TaskManagementPanel) panelMap.get(tabPane.getSelectionModel().getSelectedItem());
                assertEquals("task-done", ReflectionTestUtils.getField(tasksPanel, "selectedTaskId"));

                // Set a blocking search filter and deep-link to activeTask — filters must clear.
                TextField search = (TextField) ReflectionTestUtils.getField(tasksPanel, "searchField");
                search.setText("nonexistent-filter-xyz");
                ReflectionTestUtils.invokeMethod(tasksPanel, "rebuildTaskList");
                nav.openTask("task-open");
                assertEquals("", search.getText());
                assertEquals("task-open", ReflectionTestUtils.getField(tasksPanel, "selectedTaskId"));
            });

            // 2. Deep-link to Study Planner for a chosen date.
            onFx(() -> nav.openPlannerDate(targetPlannerDate));
            onFx(() -> {
                TabPane tabPane = (TabPane) ReflectionTestUtils.getField(ui, "tabPane");
                assertEquals("Study Planner", tabPane.getSelectionModel().getSelectedItem().getText());
                Map<Tab, RefreshablePanel> panelMap =
                        (Map<Tab, RefreshablePanel>) ReflectionTestUtils.getField(ui, "panelMap");
                StudyPlannerPanel plannerPanel = (StudyPlannerPanel) panelMap.get(tabPane.getSelectionModel().getSelectedItem());
                assertEquals(targetPlannerDate, ReflectionTestUtils.getField(plannerPanel, "displayDate"));
            });

            // 3. Deep-link to Reflection Diary for a chosen date in Write mode.
            onFx(() -> nav.openDiaryDate(targetDiaryDate));
            onFx(() -> {
                TabPane tabPane = (TabPane) ReflectionTestUtils.getField(ui, "tabPane");
                assertEquals("Reflection Diary", tabPane.getSelectionModel().getSelectedItem().getText());
                Map<Tab, RefreshablePanel> panelMap =
                        (Map<Tab, RefreshablePanel>) ReflectionTestUtils.getField(ui, "panelMap");
                ReflectionDiaryPanel diaryPanel = (ReflectionDiaryPanel) panelMap.get(tabPane.getSelectionModel().getSelectedItem());
                assertEquals(targetDiaryDate, ReflectionTestUtils.getField(diaryPanel, "openDate"));
                TextArea editor = (TextArea) ReflectionTestUtils.getField(diaryPanel, "editor");
                assertEquals("Deep linked reflection text", editor.getText());
            });

            // 4. Open singleton Profile window and verify notifyDataChanged triggers a live refresh.
            onFx(() -> ReflectionTestUtils.invokeMethod(ui, "showProfileWindow"));
            onFx(() -> { });
            verify(scoringService, times(1)).loadProfileSnapshot(anyInt());

            onFx(nav::notifyDataChanged);
            onFx(() -> { });
            verify(scoringService, atLeast(2)).loadProfileSnapshot(anyInt());
        } finally {
            onFx(() -> {
                Stage profileStage = (Stage) ReflectionTestUtils.getField(ui, "profileStage");
                if (profileStage != null) {
                    profileStage.close();
                }
                if (stageHolder[0] != null) {
                    stageHolder[0].close();
                }
            });
        }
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
