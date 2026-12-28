package com.studysync.presentation.ui.components;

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
import com.studysync.integration.drive.GoogleDriveService.SyncStatus;
import com.studysync.presentation.ui.UiExecutor;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PhaseOneAsyncAndLazyUiTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 4, 15);

    @BeforeAll
    static void startJavaFx() throws Exception {
        SessionVisibilityTest.startJavaFx();
        onFx(() -> Platform.setImplicitExit(false));
    }

    @Test
    @SuppressWarnings("unchecked")
    void calendarDiscardsStaleAsyncRangeLoadWhenNewerNavigationCompletesFirst() throws Exception {
        StudyService studyService = mock(StudyService.class);
        TaskService taskService = mock(TaskService.class);
        ScoringService scoringService = mock(ScoringService.class);
        DateTimeService dateTimeService = mock(DateTimeService.class);
        when(dateTimeService.getCurrentDate()).thenReturn(TODAY);
        when(studyService.getOffDays(any(), any())).thenReturn(Map.of());
        when(studyService.getGoalsInRange(any(), any())).thenReturn(List.of());
        when(studyService.getTaskIdsWithPlannedGoals()).thenReturn(Set.of());
        when(scoringService.scoreByDate(any(), any(), any())).thenReturn(Map.of());

        Task freshTask = new Task("may-task", "May Fresh Task", "", "Study",
                new TaskPriority(3), LocalDate.of(2026, 5, 10), TaskStatus.OPEN, 0);
        Task staleTask = new Task("apr-task", "April Stale Task", "", "Study",
                new TaskPriority(3), LocalDate.of(2026, 4, 10), TaskStatus.OPEN, 0);
        // The second queued load runs first, then the older queued load runs second.
        when(taskService.getTasks()).thenReturn(List.of(freshTask), List.of(staleTask));

        Deque<Runnable> pendingJobs = new ArrayDeque<>();
        CalendarViewPanel[] panelHolder = new CalendarViewPanel[1];
        onFx(() -> {
            panelHolder[0] = new CalendarViewPanel(
                    studyService, taskService, scoringService, dateTimeService, pendingJobs::add, false);
            panelHolder[0].updateDisplay();
            ReflectionTestUtils.invokeMethod(panelHolder[0], "shift", 1);
            Label loadingLabel = (Label) ReflectionTestUtils.getField(panelHolder[0], "loadingLabel");
            assertNotNull(loadingLabel);
            assertTrue(loadingLabel.isVisible(), "Loading indicator should show while range load is in flight");
        });
        assertEquals(2, pendingJobs.size());

        // Complete newer load (#2) first.
        pendingJobs.removeLast().run();
        onFx(() -> {
            Map<String, Task> tasksById = (Map<String, Task>) ReflectionTestUtils.getField(panelHolder[0], "tasksById");
            assertNotNull(tasksById);
            assertTrue(tasksById.containsKey("may-task"));
            assertFalse(tasksById.containsKey("apr-task"));
            Label loadingLabel = (Label) ReflectionTestUtils.getField(panelHolder[0], "loadingLabel");
            assertFalse(loadingLabel.isVisible());
        });

        // Now complete stale load (#1) — it must be discarded.
        pendingJobs.removeFirst().run();
        onFx(() -> {
            Map<String, Task> tasksById = (Map<String, Task>) ReflectionTestUtils.getField(panelHolder[0], "tasksById");
            assertTrue(tasksById.containsKey("may-task"), "Newer snapshot must stay visible");
            assertFalse(tasksById.containsKey("apr-task"), "Stale snapshot must be discarded");
        });
    }

    @Test
    void profileDiscardsStaleAnalyticsAndDriveStatusWhenNewerRefreshCompletesFirst() throws Exception {
        StudyService studyService = mock(StudyService.class);
        DateTimeService dateTimeService = mock(DateTimeService.class);
        ScoringService scoringService = mock(ScoringService.class);
        GoogleDriveService driveService = mock(GoogleDriveService.class);

        when(dateTimeService.getCurrentDate()).thenReturn(TODAY);
        when(studyService.getStudyGoals()).thenReturn(List.of());
        when(driveService.isIntegrationEnabled()).thenReturn(true);
        when(driveService.isSignedIn()).thenReturn(true);
        when(driveService.getSignedInAccountEmail()).thenReturn(Optional.of("user@example.com"));

        ScoreBreakdown freshScore = new ScoreBreakdown(500, 400, 60, 40, 82.0, 10, 600, 4.5, 4, 0, 0, 4, 2, 30);
        ScoreBreakdown staleScore = new ScoreBreakdown(40, 40, 0, 0, 20.0, 1, 60, 2.0, 0, 0, 0, 0, 0, 30);
        // Newer refresh runs first, older refresh runs second.
        when(scoringService.loadProfileSnapshot(30)).thenReturn(
                new ScoringService.ProfileSnapshot(freshScore, 7, Map.of()),
                new ScoringService.ProfileSnapshot(staleScore, 1, Map.of()));
        when(driveService.checkSyncStatus()).thenReturn(SyncStatus.UP_TO_DATE, SyncStatus.CONFLICT);

        List<Runnable> pendingJobs = new ArrayList<>();
        ProfileViewPanel[] panelHolder = new ProfileViewPanel[1];
        onFx(() -> {
            panelHolder[0] = new ProfileViewPanel(
                    studyService, dateTimeService, scoringService, driveService, pendingJobs::add);
            // Two back-to-back refreshes queue [analytics#1, drive#1, analytics#2, drive#2].
            panelHolder[0].updateDisplay();
            panelHolder[0].updateDisplay();
        });
        assertEquals(4, pendingJobs.size());

        // Complete generation #2 first.
        pendingJobs.get(2).run();
        pendingJobs.get(3).run();
        onFx(() -> {
            Label summary = (Label) ReflectionTestUtils.getField(panelHolder[0], "profileSummaryLabel");
            SyncStatus status = (SyncStatus) ReflectionTestUtils.getField(panelHolder[0], "lastKnownSyncStatus");
            assertNotNull(summary);
            assertTrue(summary.getText().contains("10 sessions"), summary.getText());
            assertEquals(SyncStatus.UP_TO_DATE, status);
        });

        // Complete stale generation #1 afterward — both results must be ignored.
        pendingJobs.get(0).run();
        pendingJobs.get(1).run();
        onFx(() -> {
            Label summary = (Label) ReflectionTestUtils.getField(panelHolder[0], "profileSummaryLabel");
            SyncStatus status = (SyncStatus) ReflectionTestUtils.getField(panelHolder[0], "lastKnownSyncStatus");
            assertTrue(summary.getText().contains("10 sessions"), "Stale analytics overwrote fresh summary");
            assertEquals(SyncStatus.UP_TO_DATE, status, "Stale Drive check overwrote fresh sync status");
        });
    }

    @Test
    void diaryReadModeUsesVirtualizedListViewWithoutWebViewAndDateLinkOpensWriteMode() throws Exception {
        StudyService studyService = mock(StudyService.class);
        DateTimeService dateTimeService = mock(DateTimeService.class);
        LocalDate apr14 = LocalDate.of(2026, 4, 14);
        LocalDate apr15 = LocalDate.of(2026, 4, 15);
        DailyReflection entry14 = reflection(apr14, "# April 14\n\nFocused on **graph theory**.");
        DailyReflection entry15 = reflection(apr15, "# April 15\n\nReviewed notes.");

        when(dateTimeService.getCurrentDate()).thenReturn(apr15);
        when(studyService.getAllDailyReflections()).thenReturn(List.of(entry15, entry14));
        when(studyService.getDailyReflectionForDate(apr15)).thenReturn(Optional.of(entry15));
        when(studyService.getDailyReflectionForDate(apr14)).thenReturn(Optional.of(entry14));

        Stage[] stageHolder = new Stage[1];
        try {
            onFx(() -> {
                ReflectionDiaryPanel panel = new ReflectionDiaryPanel(
                        studyService, dateTimeService, url -> { }, UiExecutor.direct(), true);
                Stage stage = new Stage();
                stage.setScene(new Scene(panel, 960, 640));
                stage.show();
                stageHolder[0] = stage;
            });
            onFx(() -> { });

            onFx(() -> {
                ReflectionDiaryPanel panel = (ReflectionDiaryPanel) stageHolder[0].getScene().getRoot();
                ToggleButton readToggle = (ToggleButton) ReflectionTestUtils.getField(panel, "readToggle");
                assertNotNull(readToggle);
                readToggle.setSelected(true);
                panel.applyCss();
                panel.layout();

                ListView<?> feedList = (ListView<?>) ReflectionTestUtils.getField(panel, "feedList");
                assertNotNull(feedList);
                assertTrue(feedList.isVisible());
                assertEquals(2, feedList.getItems().size());
                assertFalse(containsWebView(panel), "Diary Read mode must not instantiate any WebView");

                Hyperlink apr14Link = findHyperlinkContaining(feedList, "April 14, 2026");
                assertNotNull(apr14Link, "Expected virtualized FeedCell date Hyperlink for April 14, 2026");
                apr14Link.fire();

                ToggleButton writeToggle = (ToggleButton) ReflectionTestUtils.getField(panel, "writeToggle");
                TextArea editor = (TextArea) ReflectionTestUtils.getField(panel, "editor");
                assertTrue(writeToggle.isSelected(), "Clicking date link should switch to Write mode");
                assertTrue(editor.isVisible());
                assertEquals(entry14.getReflectionText(), editor.getText());
            });
        } finally {
            if (stageHolder[0] != null) {
                onFx(stageHolder[0]::close);
            }
        }
    }

    @Test
    void diaryExportAllRunsFileWritesOnBackgroundExecutor(@TempDir Path tempDir) throws Exception {
        StudyService studyService = mock(StudyService.class);
        DateTimeService dateTimeService = mock(DateTimeService.class);
        when(dateTimeService.getCurrentDate()).thenReturn(TODAY);

        DailyReflection entry1 = reflection(LocalDate.of(2026, 4, 14), "# Day 1");
        DailyReflection entry2 = reflection(LocalDate.of(2026, 4, 15), "# Day 2\n");

        ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "diary-export-worker"));
        AtomicReference<String> executionThread = new AtomicReference<>();
        CountDownLatch exportFinished = new CountDownLatch(1);
        Executor trackingExecutor = command -> worker.execute(() -> {
            executionThread.set(Thread.currentThread().getName());
            try {
                command.run();
            } finally {
                exportFinished.countDown();
            }
        });

        try {
            ReflectionDiaryPanel[] panelHolder = new ReflectionDiaryPanel[1];
            onFx(() -> {
                panelHolder[0] = new ReflectionDiaryPanel(
                        studyService, dateTimeService, url -> { }, trackingExecutor, false);
                panelHolder[0].exportAllToFolder(List.of(entry1, entry2), tempDir);
            });

            assertTrue(exportFinished.await(10, TimeUnit.SECONDS), "Background export did not finish");
            assertEquals("diary-export-worker", executionThread.get(),
                    "Export file writes must run off the FX thread on backgroundExecutor");

            // Drain FX completion callback.
            onFx(() -> {
                Label status = (Label) ReflectionTestUtils.getField(panelHolder[0], "status");
                assertNotNull(status);
                assertTrue(status.getText().contains("Exported 2 entries"), status.getText());
            });

            assertEquals("# Day 1" + System.lineSeparator(), Files.readString(tempDir.resolve("2026-04-14.md")));
            assertEquals("# Day 2\n", Files.readString(tempDir.resolve("2026-04-15.md")));
        } finally {
            worker.shutdownNow();
        }
    }

    @Test
    void taskManagementReusesSingleMarkdownViewAndComputesEstimatesInMemory() throws Exception {
        TaskService taskService = mock(TaskService.class);
        CategoryService categoryService = mock(CategoryService.class);
        StudyService studyService = mock(StudyService.class);
        DateTimeService dateTimeService = mock(DateTimeService.class);

        when(dateTimeService.getCurrentDate()).thenReturn(TODAY);
        when(categoryService.getCategories()).thenReturn(List.of(new TaskCategory("Study")));
        when(taskService.getTaskLinks(any())).thenReturn(List.of());

        Task parent = new Task("p-1", "Parent Task", "Parent desc", "Study",
                new TaskPriority(3), TODAY.plusDays(3), TaskStatus.OPEN, 0);
        parent.setEstimatedHours(2);
        parent.setNotes("# Parent Notes");

        Task activeChild = new Task("c-1", "Active Child", "", "Study",
                new TaskPriority(2), TODAY.plusDays(2), TaskStatus.OPEN, 0);
        activeChild.setParentId("p-1");
        activeChild.setEstimatedHours(3);
        activeChild.setNotes("# Child Notes");

        Task cancelledChild = new Task("c-2", "Cancelled Child", "", "Study",
                new TaskPriority(1), TODAY.plusDays(2), TaskStatus.CANCELLED, 0);
        cancelledChild.setParentId("p-1");
        cancelledChild.setEstimatedHours(5);

        when(taskService.getTasks()).thenReturn(List.of(parent, activeChild, cancelledChild));

        onFx(() -> {
            try (var goals = mockStatic(StudyGoal.class)) {
                goals.when(() -> StudyGoal.findByTaskId(any())).thenReturn(List.of());

                TaskManagementPanel panel = new TaskManagementPanel(
                        taskService, categoryService, studyService, dateTimeService,
                        null, node -> { }, () -> { }, true);

                ReflectionTestUtils.invokeMethod(panel, "selectTask", "p-1");
                VBox details = (VBox) ReflectionTestUtils.getField(panel, "taskDetails");
                assertNotNull(details);
                assertFalse(containsWebView(panel), "Task details must not instantiate any WebView");

                MarkdownView firstView = findNodeOfType(details, MarkdownView.class);
                assertNotNull(firstView);
                assertTrue(collectLabelTexts(details).contains("Own estimate: 2 h"));
                assertTrue(collectLabelTexts(details).contains("Subtasks' total: 3 h"));
                verify(taskService, never()).getTaskEstimates(any());

                ReflectionTestUtils.invokeMethod(panel, "selectTask", "c-1");
                MarkdownView secondView = findNodeOfType(details, MarkdownView.class);
                assertSame(firstView, secondView, "Switching tasks should reuse the same MarkdownView instance");
                assertTrue(collectTextNodes(secondView).contains("Child Notes"));
                verify(taskService, never()).getTaskEstimates(any());
            }
        });
    }

    private static boolean containsWebView(Node node) {
        if (node.getClass().getName().contains("WebView")) {
            return true;
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                if (containsWebView(child)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Hyperlink findHyperlinkContaining(Node node, String needle) {
        if (node instanceof Hyperlink link && link.getText() != null && link.getText().contains(needle)) {
            return link;
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                Hyperlink found = findHyperlinkContaining(child, needle);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static <T extends Node> T findNodeOfType(Node node, Class<T> type) {
        if (type.isInstance(node)) {
            return type.cast(node);
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                T found = findNodeOfType(child, type);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static List<String> collectLabelTexts(Node node) {
        List<String> texts = new ArrayList<>();
        if (node instanceof Label label && label.getText() != null) {
            texts.add(label.getText());
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                texts.addAll(collectLabelTexts(child));
            }
        }
        return texts;
    }

    private static String collectTextNodes(Node node) {
        StringBuilder sb = new StringBuilder();
        if (node instanceof javafx.scene.text.Text text && text.getText() != null) {
            sb.append(text.getText());
        } else if (node instanceof javafx.scene.control.Labeled labeled && labeled.getText() != null) {
            sb.append(labeled.getText());
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                sb.append(collectTextNodes(child));
            }
        }
        return sb.toString();
    }

    private static DailyReflection reflection(LocalDate date, String text) {
        DailyReflection entry = new DailyReflection();
        entry.setDate(date);
        entry.setReflectionText(text);
        return entry;
    }

    private static void onFx(Runnable action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(action, null);
        Platform.runLater(task);
        task.get(10, TimeUnit.SECONDS);
    }
}
