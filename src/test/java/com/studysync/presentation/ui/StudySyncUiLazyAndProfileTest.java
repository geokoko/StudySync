package com.studysync.presentation.ui;

import com.studysync.domain.service.CategoryService;
import com.studysync.domain.service.DateTimeService;
import com.studysync.domain.service.ScoreBreakdown;
import com.studysync.domain.service.ScoringService;
import com.studysync.domain.service.StudyService;
import com.studysync.domain.service.TaskService;
import com.studysync.integration.drive.GoogleDriveService;
import com.studysync.integration.drive.GoogleDriveService.SyncStatus;
import com.studysync.presentation.ui.components.RefreshablePanel;
import javafx.application.Platform;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StudySyncUiLazyAndProfileTest {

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
        when(taskService.getMissedRecurringOccurrences(any())).thenReturn(List.of());
        when(categoryService.getCategories()).thenReturn(List.of());
        when(studyService.getOffDays(any(), any())).thenReturn(Map.of());
        when(studyService.getGoalsInRange(any(), any())).thenReturn(List.of());
        when(studyService.getGoalsForDate(any())).thenReturn(List.of());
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
        doAnswer(invocation -> {
            invocation.getArgument(0, Runnable.class).run();
            return null;
        }).when(driveService).runStartupMaintenanceWithoutDirtyTracking(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void startupInitializesOnlyActiveTabAndLazilyInitializesHiddenTabsOnSelection() throws Exception {
        when(driveService.isIntegrationEnabled()).thenReturn(false);

        StudySyncUI ui = new StudySyncUI(taskService, categoryService, studyService,
                dateTimeService, scoringService, driveService, UiExecutor.direct());
        Stage[] stageHolder = new Stage[1];
        try {
            onFx(() -> {
                stageHolder[0] = new Stage();
                ui.start(stageHolder[0], null);
            });
            // Drain Platform.runLater callbacks queued by the direct executor's whenComplete.
            onFx(() -> { });

            onFx(() -> {
                Map<Tab, RefreshablePanel> panelMap =
                        (Map<Tab, RefreshablePanel>) ReflectionTestUtils.getField(ui, "panelMap");
                assertNotNull(panelMap);
                assertEquals(1, panelMap.size(), "Only the active Calendar tab should be initialized at startup");
            });

            // Active Calendar tab loaded exactly once; hidden tabs never initialized or queried their views.
            verify(studyService, times(1)).getGoalsInRange(any(), any());
            verify(scoringService, times(1)).scoreByDate(any(), any(), any());
            verify(studyService, never()).getAllGoalsForDate(any());
            verify(studyService, never()).calculateDailyProgress();
            verify(studyService, never()).getAllDailyReflections();
            verify(categoryService, never()).getCategories();

            // Selecting each hidden tab initializes and refreshes it on demand.
            onFx(() -> {
                TabPane tabPane = (TabPane) ReflectionTestUtils.getField(ui, "tabPane");
                assertNotNull(tabPane);
                tabPane.getSelectionModel().select(1); // Study Planner
            });
            onFx(() -> { });
            verify(studyService).getAllGoalsForDate(any());
            verify(studyService).calculateDailyProgress();

            onFx(() -> {
                TabPane tabPane = (TabPane) ReflectionTestUtils.getField(ui, "tabPane");
                tabPane.getSelectionModel().select(2); // Reflection Diary
            });
            onFx(() -> { });
            verify(studyService).getAllDailyReflections();

            onFx(() -> {
                TabPane tabPane = (TabPane) ReflectionTestUtils.getField(ui, "tabPane");
                tabPane.getSelectionModel().select(3); // Tasks
            });
            onFx(() -> { });
            verify(categoryService).getCategories();

            onFx(() -> {
                Map<Tab, RefreshablePanel> panelMap =
                        (Map<Tab, RefreshablePanel>) ReflectionTestUtils.getField(ui, "panelMap");
                assertEquals(4, panelMap.size());
            });
        } finally {
            closeStage(stageHolder[0]);
        }
    }

    @Test
    void profileWindowIsSingletonAndLoadsAnalyticsAndDriveStatusOnceOnOpen() throws Exception {
        when(driveService.isIntegrationEnabled()).thenReturn(true);
        when(driveService.isSignedIn()).thenReturn(true);
        when(driveService.getSignedInAccountEmail()).thenReturn(Optional.of("student@example.com"));
        when(driveService.checkSyncStatus()).thenReturn(SyncStatus.UP_TO_DATE);

        StudySyncUI ui = new StudySyncUI(taskService, categoryService, studyService,
                dateTimeService, scoringService, driveService, UiExecutor.direct());
        Stage[] stageHolder = new Stage[1];
        Stage[] profileStageHolder = new Stage[1];
        try {
            onFx(() -> {
                stageHolder[0] = new Stage();
                ui.start(stageHolder[0], null);
            });
            // Let async startup Drive check settle before testing Profile opens.
            Thread.sleep(100);
            onFx(() -> { });
            clearInvocations(scoringService, driveService, studyService);

            onFx(() -> {
                ReflectionTestUtils.invokeMethod(ui, "showProfileWindow");
                profileStageHolder[0] = (Stage) ReflectionTestUtils.getField(ui, "profileStage");
                assertNotNull(profileStageHolder[0]);
                assertTrue(profileStageHolder[0].isShowing());
            });
            onFx(() -> { });

            verify(scoringService, times(1)).loadProfileSnapshot(30);
            verify(studyService, times(1)).getStudyGoals();
            verify(driveService, times(1)).checkSyncStatus();

            // Opening Profile while already showing must reuse the existing stage, not spawn another.
            onFx(() -> {
                ReflectionTestUtils.invokeMethod(ui, "showProfileWindow");
                Stage secondStage = (Stage) ReflectionTestUtils.getField(ui, "profileStage");
                assertSame(profileStageHolder[0], secondStage);
            });
            onFx(() -> { });
        } finally {
            closeStage(profileStageHolder[0]);
            closeStage(stageHolder[0]);
        }
    }

    private static void closeStage(Stage stage) throws Exception {
        if (stage != null) {
            onFx(stage::close);
        }
    }

    private static void onFx(Runnable action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(action, null);
        Platform.runLater(task);
        task.get(10, TimeUnit.SECONDS);
    }
}
