package com.studysync.domain.service;

import com.studysync.domain.entity.OffDay;
import com.studysync.domain.entity.StudyGoal;
import com.studysync.domain.entity.StudySession;
import com.studysync.domain.entity.Task;
import com.studysync.domain.exception.ValidationException;
import com.studysync.domain.valueobject.TaskPriority;
import com.studysync.domain.valueobject.TaskStatus;
import com.studysync.integration.drive.GoogleDriveService;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.interceptor.TransactionProxyFactoryBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StudyServicePersistenceTest {

    private HikariDataSource dataSource;
    private JdbcTemplate jdbcTemplate;
    private GoogleDriveService googleDriveService;
    private DateTimeService dateTimeService;
    private StudyService studyService;
    private TaskService taskService;

    @BeforeEach
    void setUp() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:studysync-persistence-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        config.setUsername("sa");
        config.setPassword("");
        config.setMaximumPoolSize(2);
        config.setMinimumIdle(1);

        dataSource = new HikariDataSource(config);
        jdbcTemplate = new JdbcTemplate(dataSource);

        // Order matters: study_sessions carries FKs to tasks and study_goals.
        createTasksTable();
        createStudyGoalsTable();
        createStudySessionsTable();
        createOffDaysTable();

        StudySession.setJdbcTemplate(jdbcTemplate);
        Task.setJdbcTemplate(jdbcTemplate);
        StudyGoal.setJdbcTemplate(jdbcTemplate);
        OffDay.setJdbcTemplate(jdbcTemplate);

        googleDriveService = mock(GoogleDriveService.class);
        when(googleDriveService.saveLocally()).thenReturn(true);

        dateTimeService = mock(DateTimeService.class);
        when(dateTimeService.getCurrentDate()).thenReturn(LocalDate.of(2026, 3, 28));

        taskService = new TaskService(mock(CategoryService.class), googleDriveService, dateTimeService);
        studyService = new StudyService(googleDriveService, dateTimeService, taskService);
    }

    @AfterEach
    void tearDown() {
        StudySession.setJdbcTemplate(null);
        Task.setJdbcTemplate(null);
        StudyGoal.setJdbcTemplate(null);
        OffDay.setJdbcTemplate(null);
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }
    }

    @Test
    void goalsCanLinkToBothParentAndSubtaskAndPlannerUsesTheirOwnDates() {
        LocalDate today = dateTimeService.getCurrentDate();
        Task parent = new Task("parent", "Parent", "", "Study", new TaskPriority(1), today.plusDays(5), TaskStatus.OPEN, 0).save();
        Task child = new Task("child", "Child", "", "Study", new TaskPriority(1), today, TaskStatus.OPEN, 0);
        child.setParentId(parent.getId());
        child.save();
        assertEquals(List.of(child), taskService.getTasksForDate(today));
        studyService.addStudyGoal("Plan the parent", today, parent.getId());
        studyService.addStudyGoal("Do the child", today, child.getId());
        assertEquals(Set.of(parent.getId(), child.getId()), studyService.getGoalsForDate(today).stream()
                .map(StudyGoal::getTaskId).collect(java.util.stream.Collectors.toSet()));
        assertEquals(2, taskService.getTasksForDate(today).size());
    }

    @Test
    void startStudySessionPersistsActiveSessionAndFlushesLocally() {
        StudySession session = studyService.startStudySession();

        assertTrue(session.isActive());
        assertFalse(session.isCompleted());
        assertNotNull(session.getStartTime());

        Integer activeCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM study_sessions WHERE id = ? AND completed = FALSE AND is_active = TRUE",
                Integer.class,
                session.getId());
        assertEquals(1, activeCount);

        verify(googleDriveService).markLocalDbDirty();
        verify(googleDriveService).scheduleLocalCheckpoint(any());
    }

    @Test
    void saveActiveSessionTextPersistsLiveNotesAcrossRestarts() {
        StudySession session = studyService.startStudySession();
        reset(googleDriveService);

        studyService.saveActiveSessionText(session, "Drafting proof outline\n- step 1");

        StudySession reloaded = studyService.getActiveSession().orElseThrow();
        assertEquals(session.getId(), reloaded.getId());
        assertEquals("Drafting proof outline\n- step 1", reloaded.getSessionText());
        verify(googleDriveService).markLocalDbDirty();
        verify(googleDriveService).scheduleLocalCheckpoint(any());

        // Ending the session keeps the live text and ignores further live-text saves.
        studyService.endStudySession(reloaded, new StudySessionEnd(4, "Wrapped up"));
        reset(googleDriveService);
        studyService.saveActiveSessionText(reloaded, "Should not overwrite");
        StudySession finished = StudySession.findById(session.getId()).orElseThrow();
        assertEquals("Drafting proof outline\n- step 1", finished.getSessionText());
        verify(googleDriveService, never()).markLocalDbDirty();
    }

    @Test
    void startStudySessionPersistsOptionalGoalAndTaskLink() {
        recurringMondayTask("task-1", LocalDate.of(2026, 3, 23));
        StudyGoal goal = new StudyGoal("Linked session goal", "task-1");
        goal.setDate(LocalDate.of(2026, 3, 28));
        goal.save();

        StudySession session = studyService.startStudySession(goal.getId(), goal.getTaskId());

        StudySession stored = StudySession.findByDate(session.getDate()).stream()
                .filter(s -> s.getId().equals(session.getId()))
                .findFirst().orElseThrow();
        assertEquals(goal.getId(), stored.getGoalId());
        assertEquals("task-1", stored.getTaskId());
    }

    @Test
    void countByGoalIdCountsEverySessionOnTheGoalWhateverItsOutcome() {
        recurringMondayTask("task-count", LocalDate.of(2026, 3, 23));
        StudyGoal goal = new StudyGoal("Counted goal", "task-count");
        goal.setDate(LocalDate.of(2026, 3, 27));
        goal.save();
        assertEquals(0L, StudySession.countByGoalId(goal.getId()));

        StudySession first = studyService.startStudySession(goal.getId(), null);
        studyService.endStudySession(first, new StudySessionEnd(4, "one"));
        studyService.processAllDelayedGoals();
        assertTrue(studyService.replanGoalForToday(goal.getId()));
        assertEquals(2, StudyGoal.findById(goal.getId()).orElseThrow().getAttemptNumber());
        StudySession second = studyService.startStudySession(goal.getId(), null);
        studyService.endStudySession(second, new StudySessionEnd(4, "two"));
        StudySession incomplete = studyService.startStudySession(goal.getId(), null);
        assertFalse(StudySession.findById(incomplete.getId()).orElseThrow().isCompleted());
        studyService.startStudySession(null, "task-count");

        assertEquals(3L, StudySession.countByGoalId(goal.getId()));

        // Achieving the goal must not change how many sessions are linked to it.
        studyService.updateStudyGoalAchievement(goal.getId(), true, null);
        assertTrue(StudyGoal.findById(goal.getId()).orElseThrow().isAchieved());
        assertEquals(3L, StudySession.countByGoalId(goal.getId()));

        assertEquals(0L, StudySession.countByGoalId(null));
        assertEquals(0L, StudySession.countByGoalId("no-such-goal"));

        StudyGoal emptyGoal = new StudyGoal("Zero sessions", "task-count");
        emptyGoal.setDate(LocalDate.of(2026, 3, 28));
        emptyGoal.save();
        assertEquals(Map.of(goal.getId(), 3L),
                StudySession.countByGoalIds(List.of(goal.getId(), emptyGoal.getId(), "no-such-goal")));
        assertTrue(StudySession.countByGoalIds(List.of()).isEmpty());
    }

    @Test
    void endStudySessionSurvivesDeletionOfLinkedGoal() {
        recurringMondayTask("task-2", LocalDate.of(2026, 3, 23));
        StudyGoal goal = new StudyGoal("Deleted mid-session", "task-2");
        goal.setDate(LocalDate.of(2026, 3, 28));
        goal.save();

        StudySession session = studyService.startStudySession(goal.getId(), "task-2");
        jdbcTemplate.update("DELETE FROM study_goals WHERE id = ?", goal.getId());

        studyService.endStudySession(session, new StudySessionEnd(3, "wrapped up"));

        StudySession stored = StudySession.findById(session.getId()).orElseThrow();
        assertTrue(stored.isCompleted());
        assertNull(stored.getGoalId());
        assertEquals("task-2", stored.getTaskId());
    }

    @Test
    void endStudySessionUpdatesExistingRowToCompletedAndFlushesLocally() {
        StudySession session = studyService.startStudySession();
        session.setSessionText("Recovered notes");

        reset(googleDriveService);
        when(googleDriveService.saveLocally()).thenReturn(true);

        studyService.endStudySession(session, new StudySessionEnd(2, "Wrapped up chapter"));

        StudySession stored = StudySession.findById(session.getId()).orElseThrow();
        assertTrue(stored.isCompleted());
        assertFalse(stored.isActive());
        assertEquals(2, stored.getFocusLevel());
        assertEquals("Wrapped up chapter", stored.getNotes());
        assertEquals("Recovered notes", stored.getSessionText());
        assertNotNull(stored.getEndTime());
        assertTrue(stored.getDurationMinutes() >= 0);

        verify(googleDriveService).markLocalDbDirty();
        verify(googleDriveService).scheduleLocalCheckpoint(any());
    }

    @Test
    void aFailedEndLeavesTheSessionRunning() {
        StudySession session = studyService.startStudySession();
        // Make only this session's completion fail at the database.
        jdbcTemplate.execute("ALTER TABLE study_sessions ADD CONSTRAINT refuse_end CHECK (NOT (id = '"
                + session.getId() + "' AND completed))");

        assertThrows(RuntimeException.class,
                () -> studyService.endStudySession(session, new StudySessionEnd(5, "Lost")));

        assertTrue(session.isActive());
        assertFalse(session.isCompleted());
        assertNull(session.getEndTime());
        assertNull(session.getNotes());
        assertEquals(0, session.getPointsEarned());
        assertTrue(StudySession.findById(session.getId()).orElseThrow().isActive());
    }

    @Test
    void findByDateRestoresPersistedIncompleteSessionMetadata() {
        LocalDate date = LocalDate.of(2026, 3, 27);
        LocalDateTime lastUpdate = LocalDateTime.of(2026, 3, 27, 18, 45);

        jdbcTemplate.update("""
                INSERT INTO study_sessions (
                    id, date, start_time, end_time, duration_minutes, completed, focus_level,
                    confidence_level, notes, session_text, is_active, last_update_time,
                    current_elapsed_minutes, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """,
                "active-session", date, LocalDateTime.of(2026, 3, 27, 18, 0), null, 45, false,
                3, 3, "In progress", "Partial notes", true, lastUpdate, 45);

        List<StudySession> sessions = StudySession.findByDate(date);

        assertEquals(1, sessions.size());
        StudySession restored = sessions.getFirst();
        assertFalse(restored.isCompleted());
        assertTrue(restored.isActive());
        assertEquals(lastUpdate, restored.getLastUpdateTime());
        assertEquals("Partial notes", restored.getSessionText());
    }

    @Test
    void updateStudyGoalAchievementFlushesCompletedGoalLocally() {
        StudyGoal goal = new StudyGoal("Finish mock exam");
        goal.setDate(LocalDate.of(2026, 3, 27));
        goal.save();

        reset(googleDriveService);
        when(googleDriveService.saveLocally()).thenReturn(true);

        studyService.updateStudyGoalAchievement(goal.getId(), true, null);

        StudyGoal stored = StudyGoal.findById(goal.getId()).orElseThrow();
        assertTrue(stored.isAchieved());

        Integer achievedAttempts = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM study_goal_attempts WHERE goal_id = ? AND outcome = 'ACHIEVED'",
                Integer.class,
                goal.getId());
        assertEquals(1, achievedAttempts);

        verify(googleDriveService).markLocalDbDirty();
        verify(googleDriveService).scheduleLocalCheckpoint(any());
    }

    @Test
    void overdueGoalAttemptBecomesMissedAndCanBeReplanned() {
        StudyGoal goal = new StudyGoal("Review missed topic");
        goal.setDate(LocalDate.of(2026, 3, 27));
        goal.save();

        reset(googleDriveService);
        when(googleDriveService.saveLocally()).thenReturn(true);

        StudyService.GoalDelayProcessingResult result = studyService.processAllDelayedGoals();

        assertEquals(1, result.missedAttempts());
        assertEquals(1, StudyGoal.findDelayedAndNotReplanned().size());

        assertTrue(studyService.replanGoalForToday(goal.getId()));

        List<StudyGoal> todayGoals = studyService.getStudyGoalsForDate(LocalDate.of(2026, 3, 28));
        assertEquals(1, todayGoals.size());
        assertEquals(2, todayGoals.getFirst().getAttemptNumber());
        assertEquals(1, todayGoals.getFirst().getMissedAttemptCount());

        Integer attempts = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM study_goal_attempts WHERE goal_id = ?",
                Integer.class,
                goal.getId());
        assertEquals(2, attempts);
    }

    @Test
    void explicitlyAbandonedGoalIsNotOfferedForRetry() {
        StudyGoal goal = new StudyGoal("Drop this goal");
        goal.setDate(LocalDate.of(2026, 3, 27));
        goal.save();

        studyService.processAllDelayedGoals();
        assertEquals(1, StudyGoal.findDelayedAndNotReplanned().size());

        assertTrue(studyService.dropGoal(goal.getId(), null));

        StudyGoal stored = StudyGoal.findById(goal.getId()).orElseThrow();
        assertEquals(StudyGoal.GoalStatus.ABANDONED, stored.getStatus());
        assertTrue(stored.isAbandonedExplicitly());
        assertTrue(StudyGoal.findDelayedAndNotReplanned().isEmpty());
    }

    @Test
    void droppingAPendingGoalPreservesItsChecklistSessionsAndTaskWithoutAddingAMiss() {
        LocalDate today = dateTimeService.getCurrentDate();
        Task linked = recurringMondayTask("drop-task", today.minusDays(5));
        StudyGoal goal = new StudyGoal("No longer achievable", linked.getId());
        goal.setDate(today);
        goal.setDoneCriteria("[x] Research\n[ ] Implement");
        goal.save();
        StudySession session = studyService.startStudySession(goal.getId(), linked.getId());
        studyService.endStudySession(session, new StudySessionEnd(3, "Useful research"));
        TaskStatus statusBefore = Task.findById(linked.getId()).orElseThrow().getStatus();
        reset(googleDriveService);
        when(googleDriveService.saveLocally()).thenReturn(true);

        assertTrue(studyService.dropGoal(goal.getId(), "  Dependency is unavailable  "));

        StudyGoal stored = StudyGoal.findById(goal.getId()).orElseThrow();
        assertTrue(stored.isDropped());
        assertTrue(stored.isDroppedAttempt());
        assertFalse(stored.isFailed());
        assertEquals("Dependency is unavailable", stored.getDropReason());
        assertEquals(goal.getDoneCriteria(), stored.getDoneCriteria());
        assertEquals(0, stored.getMissedAttemptCount());
        assertEquals(goal.getId(), StudySession.findById(session.getId()).orElseThrow().getGoalId());
        assertEquals(statusBefore, Task.findById(linked.getId()).orElseThrow().getStatus());
        assertTrue(studyService.getTodayGoals().isEmpty());
        assertTrue(StudyGoal.findDelayedAndNotReplanned().isEmpty());
        verify(googleDriveService).markLocalDbDirty();

        studyService.updateStudyGoalAchievement(goal.getId(), true, null);
        studyService.setGoalCriterionDone(goal.getId(), 1, true);
        stored = StudyGoal.findById(goal.getId()).orElseThrow();
        assertTrue(stored.isDroppedAttempt());
        assertFalse(stored.getCriteria().get(1).done());
    }

    @Test
    void droppingAMissedGoalPreservesItsMissAndReopeningCreatesANewDatedAttempt() {
        LocalDate today = dateTimeService.getCurrentDate();
        StudyGoal missed = missedGoal("Try something else", null, today.minusDays(2));
        missed.setDoneCriteria("[x] Read\n[ ] Practice");
        missed.setReasonIfNotAchieved("Ran out of time");
        missed.save();

        assertTrue(studyService.dropGoal(missed.getId(), "No longer relevant"));
        StudyGoal dropped = StudyGoal.findById(missed.getId()).orElseThrow();
        assertTrue(dropped.isDropped());
        assertTrue(dropped.isFailed());
        assertEquals("Ran out of time", dropped.getReasonIfNotAchieved());
        assertEquals(1, dropped.getMissedAttemptCount());
        assertFalse(studyService.dropGoal(missed.getId(), "Overwrite reason"));
        assertThrows(ValidationException.class,
                () -> studyService.reopenDroppedGoal(missed.getId(), today.minusDays(1)));

        assertTrue(studyService.reopenDroppedGoal(missed.getId(), today.plusDays(1)));
        StudyGoal reopened = StudyGoal.findById(missed.getId()).orElseThrow();
        assertFalse(reopened.isDropped());
        assertFalse(reopened.isAbandonedExplicitly());
        assertEquals(StudyGoal.AttemptOutcome.PENDING, reopened.getAttemptOutcome());
        assertEquals(today.plusDays(1), reopened.getDate());
        assertEquals(missed.getDoneCriteria(), reopened.getDoneCriteria());
        assertEquals(2, StudyGoal.findAll().size());
        assertEquals(StudyGoal.AttemptOutcome.MISSED,
                StudyGoal.findAllByDate(missed.getDate()).getFirst().getAttemptOutcome());
        assertFalse(studyService.reopenDroppedGoal(missed.getId(), today));
    }

    @Test
    void manuallyMissingAnAttemptAllowsASameDayRetryAndStaleActionsCannotFailThatRetry() {
        LocalDate today = dateTimeService.getCurrentDate();
        StudyGoal goal = new StudyGoal("First try");
        goal.setDate(today);
        goal.save();
        String originalAttempt = goal.getAttemptId();

        assertTrue(studyService.markGoalAttemptMissed(goal.getId(), originalAttempt));
        assertEquals(StudyGoal.GoalStatus.ACTIVE, StudyGoal.findById(goal.getId()).orElseThrow().getStatus());
        assertEquals(List.of(goal.getId()), StudyGoal.findDelayedAndNotReplanned().stream().map(StudyGoal::getId).toList());
        assertTrue(studyService.planGoalAttempt(goal.getId(), today));
        assertFalse(studyService.markGoalAttemptMissed(goal.getId(), originalAttempt));
        assertEquals(StudyGoal.AttemptOutcome.PENDING, StudyGoal.findById(goal.getId()).orElseThrow().getAttemptOutcome());

        StudyGoal future = new StudyGoal("Future try");
        future.setDate(today.plusDays(1));
        future.save();
        assertFalse(studyService.markGoalAttemptMissed(future.getId(), future.getAttemptId()));
        assertFalse(studyService.markGoalAttemptMissed(future.getId(), originalAttempt));
    }

    @Test
    void dailyProgressIncludesManualMissesButExcludesDroppedAttempts() {
        LocalDate today = dateTimeService.getCurrentDate();
        StudyGoal done = new StudyGoal("Done");
        done.setDate(today);
        done.setAchieved(true);
        done.save();
        StudyGoal missed = new StudyGoal("Missed");
        missed.setDate(today);
        missed.save();
        StudyGoal dropped = new StudyGoal("Dropped");
        dropped.setDate(today);
        dropped.save();
        assertTrue(studyService.markGoalAttemptMissed(missed.getId(), missed.getAttemptId()));
        assertTrue(studyService.dropGoal(dropped.getId(), null));
        assertEquals(50, studyService.calculateDailyProgress());
    }

    @Test
    void abandonedGoalCannotBeReplannedThroughServiceOrEntity() {
        StudyGoal abandoned = missedGoal("Abandoned retry guard", null, LocalDate.of(2026, 3, 24));

        assertTrue(studyService.dropGoal(abandoned.getId(), null));
        Integer beforeAttempts = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM study_goal_attempts WHERE goal_id = ?
                """, Integer.class, abandoned.getId());

        assertFalse(studyService.replanGoalForToday(abandoned.getId()));
        assertFalse(StudyGoal.createReplanAttempt(abandoned.getId(), LocalDate.of(2026, 3, 28)));

        Integer afterAttempts = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM study_goal_attempts WHERE goal_id = ?
                """, Integer.class, abandoned.getId());
        assertEquals(beforeAttempts, afterAttempts);
    }

    @Test
    void achievedGoalCannotBeAbandoned() {
        StudyGoal goal = new StudyGoal("Achieved abandon guard");
        goal.setDate(LocalDate.of(2026, 3, 27));
        goal.save();
        studyService.updateStudyGoalAchievement(goal.getId(), true, null);

        assertFalse(studyService.dropGoal(goal.getId(), null));

        StudyGoal stored = StudyGoal.findById(goal.getId()).orElseThrow();
        assertEquals(StudyGoal.GoalStatus.ACHIEVED, stored.getStatus());
        Integer achievedAttempts = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM study_goal_attempts WHERE goal_id = ? AND outcome = 'ACHIEVED'",
                Integer.class,
                goal.getId());
        assertEquals(1, achievedAttempts);
    }

    @Test
    void planGoalAttemptRejectsPastDates() {
        StudyGoal goal = missedGoal("Past retry guard", null, LocalDate.of(2026, 3, 24));

        assertThrows(ValidationException.class,
                () -> studyService.planGoalAttempt(goal.getId(), LocalDate.of(2026, 3, 27)));

        Integer attempts = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM study_goal_attempts WHERE goal_id = ?",
                Integer.class,
                goal.getId());
        assertEquals(1, attempts);
    }

    @Test
    void getDelayedGoalsForReplanningReturnsOnlyRetryableGoalsForRequestedTask() {
        StudyGoal retryable = missedGoal("Retry for requested task", "task-1", LocalDate.of(2026, 3, 24));
        StudyGoal otherTask = missedGoal("Retry for another task", "task-2", LocalDate.of(2026, 3, 24));
        StudyGoal alreadyReplanned = missedGoal("Already has pending retry", "task-1", LocalDate.of(2026, 3, 25));
        StudyGoal abandoned = missedGoal("Abandoned requested task goal", "task-1", LocalDate.of(2026, 3, 26));
        StudyGoal achieved = missedGoal("Achieved requested task goal", "task-1", LocalDate.of(2026, 3, 27));

        assertTrue(StudyGoal.createReplanAttempt(alreadyReplanned.getId(), LocalDate.of(2026, 3, 28)));
        assertTrue(studyService.dropGoal(abandoned.getId(), null));
        jdbcTemplate.update("""
                UPDATE study_goal_attempts
                SET outcome = 'ACHIEVED', outcome_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP
                WHERE goal_id = ?
                """, achieved.getId());
        jdbcTemplate.update("""
                UPDATE study_goals
                SET status = 'ACHIEVED', achieved = TRUE, updated_at = CURRENT_TIMESTAMP
                WHERE id = ?
                """, achieved.getId());

        List<StudyGoal> taskOneRetries = studyService.getDelayedGoalsForReplanning("task-1");

        assertEquals(1, taskOneRetries.size());
        assertEquals(retryable.getId(), taskOneRetries.getFirst().getId());
        assertEquals(List.of(otherTask.getId()),
                studyService.getDelayedGoalsForReplanning("task-2").stream()
                        .map(StudyGoal::getId)
                        .toList());
        assertTrue(studyService.getDelayedGoalsForReplanning(null).isEmpty());
        assertTrue(studyService.getDelayedGoalsForReplanning(" ").isEmpty());
    }

    @Test
    void getUnlinkedDelayedGoalsForReplanningReturnsOnlyRetryableUnlinkedGoals() {
        StudyGoal retryable = missedGoal("Retry without task", null, LocalDate.of(2026, 3, 24));
        StudyGoal linked = missedGoal("Linked retry", "task-1", LocalDate.of(2026, 3, 24));
        StudyGoal alreadyReplanned = missedGoal("Unlinked already replanned", null, LocalDate.of(2026, 3, 25));
        StudyGoal abandoned = missedGoal("Unlinked abandoned", null, LocalDate.of(2026, 3, 26));
        StudyGoal achieved = missedGoal("Unlinked achieved", null, LocalDate.of(2026, 3, 27));

        assertTrue(StudyGoal.createReplanAttempt(alreadyReplanned.getId(), LocalDate.of(2026, 3, 28)));
        assertTrue(studyService.dropGoal(abandoned.getId(), null));
        jdbcTemplate.update("""
                UPDATE study_goal_attempts
                SET outcome = 'ACHIEVED', outcome_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP
                WHERE goal_id = ?
                """, achieved.getId());
        jdbcTemplate.update("""
                UPDATE study_goals
                SET status = 'ACHIEVED', achieved = TRUE, updated_at = CURRENT_TIMESTAMP
                WHERE id = ?
                """, achieved.getId());

        List<StudyGoal> retries = studyService.getUnlinkedDelayedGoalsForReplanning();

        assertEquals(List.of(retryable.getId()), retries.stream().map(StudyGoal::getId).toList());
        assertFalse(retries.stream().map(StudyGoal::getId).toList().contains(linked.getId()));
    }

    @Test
    void completedRetryHandlesOriginalMissedRecurringTaskOccurrence() {
        LocalDate occurrenceDate = LocalDate.of(2026, 3, 30);
        LocalDate retryDate = LocalDate.of(2026, 3, 31);
        Task task = recurringMondayTask("recurring-task", occurrenceDate.minusWeeks(1));
        StudyGoal goal = missedGoal("Retry original occurrence", task.getId(), occurrenceDate);

        assertEquals(List.of(task.getId()), missedTaskIdsFor(retryDate));

        assertTrue(StudyGoal.createReplanAttempt(goal.getId(), retryDate));
        assertTrue(StudyGoal.markCurrentAttemptAchieved(goal.getId(), null));

        assertTrue(taskService.getMissedRecurringOccurrences(retryDate).isEmpty());
        assertTrue(taskService.isOccurrenceHandled(task, occurrenceDate));
        assertTrue(StudyGoal.findHandledTaskDatePairs(occurrenceDate, retryDate)
                .contains(task.getId() + "|" + occurrenceDate));
    }

    @Test
    void unrelatedLaterAchievedGoalDoesNotHandleMissedRecurringTaskOccurrence() {
        LocalDate occurrenceDate = LocalDate.of(2026, 3, 30);
        LocalDate laterDate = LocalDate.of(2026, 3, 31);
        Task task = recurringMondayTask("recurring-task", occurrenceDate.minusWeeks(1));
        missedGoal("Missed original occurrence", task.getId(), occurrenceDate);
        StudyGoal unrelated = new StudyGoal("Unrelated later goal");
        unrelated.setTaskId(task.getId());
        unrelated.setDate(laterDate);
        unrelated.save();

        assertTrue(StudyGoal.markCurrentAttemptAchieved(unrelated.getId(), null));

        assertEquals(List.of(task.getId()), missedTaskIdsFor(laterDate));
        assertFalse(taskService.isOccurrenceHandled(task, occurrenceDate));
    }

    @Test
    void recurringFamiliesKeepIndependentOccurrencesAndOnlyManualParentCompletionEndsThem() {
        LocalDate occurrence = LocalDate.of(2026, 3, 30);
        Task parent = recurringMondayTask("parent", occurrence.minusWeeks(1));
        Task child = recurringMondayTask("child", occurrence.minusWeeks(1));
        child.setParentId(parent.getId());
        child.save();
        assertEquals(Set.of("parent", "child"), Set.copyOf(missedTaskIdsFor(occurrence.plusDays(1))));
        assertEquals(Set.of("parent", "child"), taskService.getTasksForDate(occurrence).stream()
                .map(Task::getId).collect(java.util.stream.Collectors.toSet()));
        StudyGoal goal = new StudyGoal("Child occurrence", child.getId());
        goal.setDate(occurrence);
        goal.save();
        StudyGoal.markCurrentAttemptAchieved(goal.getId(), null);
        assertEquals(List.of("parent"), missedTaskIdsFor(occurrence.plusDays(1)));
        taskService.updateTaskStatus(child, TaskStatus.COMPLETED);
        assertEquals(TaskStatus.OPEN, Task.findById(parent.getId()).orElseThrow().getStatus());
        assertEquals(List.of("parent"), taskService.getTasksForDate(occurrence.plusWeeks(1)).stream().map(Task::getId).toList());
        assertEquals(List.of("parent"), missedTaskIdsFor(occurrence.plusWeeks(1).plusDays(1)));
        taskService.updateTaskStatus(parent, TaskStatus.COMPLETED);
        assertTrue(taskService.getTasksForDate(occurrence.plusWeeks(1)).isEmpty());
        assertTrue(missedTaskIdsFor(occurrence.plusWeeks(1).plusDays(1)).isEmpty());
    }

    @Test
    void oneOffParentWaitsForPermanentCompletionOfItsRecurringChild() {
        LocalDate occurrence = LocalDate.of(2026, 3, 30);
        when(dateTimeService.getCurrentDate()).thenReturn(occurrence);
        Task parent = new Task("parent", "One-off parent", "", "Study", new TaskPriority(1),
                occurrence.plusDays(2), TaskStatus.OPEN, 0).save();
        Task child = recurringMondayTask("child", occurrence.minusWeeks(1));
        child.setParentId(parent.getId());
        child.save();
        assertEquals(List.of(child), taskService.getTasksForDate(occurrence));
        assertTrue(taskService.getTasksForDate(occurrence.plusDays(1)).isEmpty());
        assertEquals(List.of("child"), missedTaskIdsFor(occurrence.plusDays(1)));

        StudyGoal goal = new StudyGoal("Handle this Monday only", child.getId());
        goal.setDate(occurrence);
        goal.save();
        studyService.updateStudyGoalAchievement(goal.getId(), true, null);
        assertTrue(missedTaskIdsFor(occurrence.plusDays(1)).isEmpty());
        assertEquals(TaskStatus.OPEN, Task.findById(child.getId()).orElseThrow().getStatus());
        assertEquals(TaskStatus.OPEN, Task.findById(parent.getId()).orElseThrow().getStatus());
        assertTrue(taskService.getTasksForDate(occurrence.plusWeeks(1)).contains(child));
        assertEquals(List.of("child"), missedTaskIdsFor(occurrence.plusWeeks(1).plusDays(1)));

        when(dateTimeService.getCurrentDate()).thenReturn(occurrence.plusWeeks(1));
        taskService.updateTaskStatus(child, TaskStatus.COMPLETED);
        Task completedParent = Task.findById(parent.getId()).orElseThrow();
        assertEquals(TaskStatus.COMPLETED, completedParent.getStatus());
        assertEquals(occurrence.plusWeeks(1), completedParent.getCompletedAt());
        assertEquals(completedParent.getCompletedAt(), Task.findById(child.getId()).orElseThrow().getCompletedAt());
        assertFalse(completedParent.isRecurring());
        assertTrue(taskService.getTasksForDate(occurrence.plusWeeks(2)).isEmpty());
        assertTrue(missedTaskIdsFor(occurrence.plusWeeks(2).plusDays(1)).isEmpty());
    }

    @Test
    void recurringParentWithOneOffChildrenKeepsItsScheduleUntilManuallyCompleted() {
        LocalDate occurrence = LocalDate.of(2026, 3, 30);
        when(dateTimeService.getCurrentDate()).thenReturn(occurrence);
        Task parent = recurringMondayTask("parent", occurrence.minusWeeks(1));
        Task child = new Task("child", "One-off child", "", "Study", new TaskPriority(1),
                occurrence.plusDays(2), TaskStatus.OPEN, 0);
        child.setParentId(parent.getId());
        child.save();
        assertEquals(List.of(parent), taskService.getTasksForDate(occurrence));
        assertTrue(taskService.getTasksForDate(occurrence.plusDays(1)).isEmpty());
        assertEquals(List.of(child), taskService.getTasksForDate(occurrence.plusDays(2)));
        assertEquals(List.of("parent"), missedTaskIdsFor(occurrence.plusDays(1)));
        taskService.updateTaskStatus(child, TaskStatus.COMPLETED);
        assertEquals(TaskStatus.OPEN, Task.findById(parent.getId()).orElseThrow().getStatus());
        assertNull(Task.findById(parent.getId()).orElseThrow().getCompletedAt());
        assertEquals(100, Task.progress(Task.findSubtasks(parent.getId())).percentage());
        assertEquals(List.of(parent), taskService.getTasksForDate(occurrence.plusWeeks(1)));
        assertEquals(List.of("parent"), missedTaskIdsFor(occurrence.plusWeeks(1).plusDays(1)));

        taskService.updateTaskStatus(child, TaskStatus.OPEN);
        taskService.updateTaskStatus(parent, TaskStatus.COMPLETED);
        Task completedChild = Task.findById(child.getId()).orElseThrow();
        assertEquals(TaskStatus.COMPLETED, completedChild.getStatus());
        assertEquals(occurrence, completedChild.getCompletedAt());
        assertEquals(completedChild.getCompletedAt(), Task.findById(parent.getId()).orElseThrow().getCompletedAt());
        assertFalse(completedChild.isRecurring());
        assertTrue(taskService.getTasksForDate(occurrence.plusWeeks(1)).isEmpty());
        assertTrue(missedTaskIdsFor(occurrence.plusWeeks(1).plusDays(1)).isEmpty());
    }

    @Test
    void directAchievedGoalHandlesRecurringTaskOccurrence() {
        LocalDate occurrenceDate = LocalDate.of(2026, 3, 30);
        LocalDate nextDate = LocalDate.of(2026, 3, 31);
        Task task = recurringMondayTask("recurring-task", occurrenceDate.minusWeeks(1));
        StudyGoal goal = new StudyGoal("Complete scheduled occurrence");
        goal.setTaskId(task.getId());
        goal.setDate(occurrenceDate);
        goal.save();

        assertTrue(StudyGoal.markCurrentAttemptAchieved(goal.getId(), null));

        assertTrue(taskService.getMissedRecurringOccurrences(nextDate).isEmpty());
        assertTrue(taskService.isOccurrenceHandled(task, occurrenceDate));
    }

    @Test
    void goalsInRangeListEveryOutcomeInDateOrderAfterSweepingOverdueAttempts() {
        missedGoal("Missed earlier", null, LocalDate.of(2026, 3, 24));
        StudyGoal leftPending = new StudyGoal("Left pending yesterday");
        leftPending.setDate(LocalDate.of(2026, 3, 27));
        leftPending.save();
        studyService.addStudyGoal("Planned ahead", LocalDate.of(2026, 3, 30), null);
        studyService.addStudyGoal("Outside the range", LocalDate.of(2026, 4, 6), null);

        List<StudyGoal> goals = studyService.getGoalsInRange(LocalDate.of(2026, 3, 23), LocalDate.of(2026, 3, 31));

        assertEquals(List.of("Missed earlier", "Left pending yesterday", "Planned ahead"),
                goals.stream().map(StudyGoal::getDescription).toList());
        // Same as for a single day: an attempt left pending in the past reads as missed.
        assertEquals(StudyGoal.AttemptOutcome.MISSED, goals.get(1).getAttemptOutcome());
        assertEquals(StudyGoal.AttemptOutcome.PENDING, goals.get(2).getAttemptOutcome());
    }

    @Test
    void plannedGoalTaskIdsCoverOnlyLiveGoalsPendingFromToday() {
        studyService.addStudyGoal("Planned for today", LocalDate.of(2026, 3, 28), "today-task");
        studyService.addStudyGoal("Planned ahead", LocalDate.of(2026, 4, 2), "ahead-task");
        missedGoal("Missed only", "missed-task", LocalDate.of(2026, 3, 25));
        studyService.addStudyGoal("Already done", LocalDate.of(2026, 3, 28), "done-task");
        studyService.updateStudyGoalAchievement(StudyGoal.findByTaskId("done-task").getFirst().getId(), true, null);
        studyService.addStudyGoal("Dropped", LocalDate.of(2026, 3, 30), "abandoned-task");
        assertTrue(studyService.dropGoal(StudyGoal.findByTaskId("abandoned-task").getFirst().getId(), null));

        assertEquals(Set.of("today-task", "ahead-task"), studyService.getTaskIdsWithPlannedGoals());
    }

    @Test
    void addStudyGoalRejectsPastAndNullDates() {
        assertThrows(ValidationException.class, () ->
                studyService.addStudyGoal("Backdated", LocalDate.of(2026, 3, 27), null));
        assertThrows(ValidationException.class, () ->
                studyService.addStudyGoal("Missing date", null, null));
    }

    @Test
    void updateAndCompleteTaskUpdatesFieldsAndResolvesPendingGoalsInOneTransaction() {
        LocalDate today = LocalDate.of(2026, 3, 28);
        Task task = new Task("task-edit-complete", "Original title", "", "Study",
                new TaskPriority(2), today.plusDays(2), TaskStatus.OPEN, 0);
        task.save();
        studyService.addStudyGoal("Finish today", today, task.getId());
        studyService.addStudyGoal("Extra tomorrow", today.plusDays(1), task.getId());

        StudyService.PendingTaskGoals preview = studyService.previewPendingGoalsForCompletion(task);
        TaskUpdate editWithoutStatus = new TaskUpdate("Renamed title", "Updated desc", null,
                new TaskPriority(4), today.plusDays(2), null, null, null, null, "All done",
                null, null, "Final notes", null, null);

        // Stale preview from an earlier day refuses both the field update and completion atomically.
        StudyService.PendingTaskGoals stalePreview = new StudyService.PendingTaskGoals(
                today.minusDays(1), null, preview.today(), preview.later());
        assertThrows(ValidationException.class, () -> studyService.updateAndCompleteTask(
                task, editWithoutStatus, stalePreview, StudyService.PendingGoalChoice.MARK_TODAY_DONE));
        assertEquals("Original title", Task.findById(task.getId()).orElseThrow().getTitle());
        assertEquals(TaskStatus.IN_PROGRESS, Task.findById(task.getId()).orElseThrow().getStatus());

        // Fresh preview updates fields, marks today's goal done, drops later goal, and completes the task.
        studyService.updateAndCompleteTask(
                task, editWithoutStatus, preview, StudyService.PendingGoalChoice.MARK_TODAY_DONE);

        Task stored = Task.findById(task.getId()).orElseThrow();
        assertEquals("Renamed title", stored.getTitle());
        assertEquals("Final notes", stored.getNotes());
        assertEquals(TaskStatus.COMPLETED, stored.getStatus());
        List<StudyGoal> goals = StudyGoal.findByTaskId(task.getId());
        assertEquals(2, goals.size());
        assertTrue(goals.stream().filter(g -> g.getDate().equals(today)).findFirst().orElseThrow().isAchieved());
        assertTrue(goals.stream().filter(g -> g.getDate().equals(today.plusDays(1))).findFirst().orElseThrow().isDroppedAttempt());
    }

    @Test
    void taskGoalDetailsCanBeEditedAndRetriedForChosenDate() {
        studyService.addStudyGoal("Read chapter", LocalDate.of(2026, 3, 28), "task-1");

        StudyGoal pending = StudyGoal.findByTaskId("task-1").getFirst();
        assertTrue(studyService.updateStudyGoalDetails(
                pending.getId(), "Read chapter and write notes", LocalDate.of(2026, 3, 29), null));

        StudyGoal edited = StudyGoal.findById(pending.getId()).orElseThrow();
        assertEquals("Read chapter and write notes", edited.getDescription());
        assertEquals(LocalDate.of(2026, 3, 29), edited.getDate());

        jdbcTemplate.update("""
                UPDATE study_goal_attempts
                SET outcome = 'MISSED', outcome_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP
                WHERE goal_id = ?
                """, edited.getId());

        assertTrue(studyService.planGoalAttempt(edited.getId(), LocalDate.of(2026, 4, 2)));

        List<StudyGoal> attempts = StudyGoal.findByTaskId("task-1");
        assertEquals(2, attempts.size());
        StudyGoal latest = StudyGoal.findById(edited.getId()).orElseThrow();
        assertEquals(StudyGoal.AttemptOutcome.PENDING, latest.getAttemptOutcome());
        assertEquals(LocalDate.of(2026, 4, 2), latest.getDate());
        assertEquals(2, latest.getAttemptNumber());
    }

    @Test
    void criteriaRoundTripAndTicksSurviveEdit() {
        studyService.addStudyGoal("Finish chapter 5", LocalDate.of(2026, 3, 28), "task-5",
                "Read 5.1\n\n  Read 5.2  \n");

        StudyGoal goal = StudyGoal.findByTaskId("task-5").getFirst();
        assertEquals(List.of(new StudyGoal.Criterion("Read 5.1", false),
                new StudyGoal.Criterion("Read 5.2", false)), goal.getCriteria());

        studyService.setGoalCriterionDone(goal.getId(), 0, true);
        assertFalse(StudyGoal.findById(goal.getId()).orElseThrow().isAchieved());

        assertTrue(studyService.updateStudyGoalDetails(goal.getId(), "Finish chapter 5",
                LocalDate.of(2026, 3, 28), "Read 5.1\nDo the exercises"));
        StudyGoal edited = StudyGoal.findById(goal.getId()).orElseThrow();
        assertEquals(List.of(new StudyGoal.Criterion("Read 5.1", true),
                new StudyGoal.Criterion("Do the exercises", false)), edited.getCriteria());

        // null keeps the checklist, blank removes it
        assertTrue(studyService.updateStudyGoalDetails(goal.getId(), "Renamed", LocalDate.of(2026, 3, 28), null));
        assertEquals(2, StudyGoal.findById(goal.getId()).orElseThrow().getCriteria().size());
        assertTrue(studyService.updateStudyGoalDetails(goal.getId(), "Renamed", LocalDate.of(2026, 3, 28), "  "));
        assertTrue(StudyGoal.findById(goal.getId()).orElseThrow().getCriteria().isEmpty());
    }

    @Test
    void creatingAFullyTickedChecklistAchievesTheGoal() {
        studyService.addStudyGoal("Already read", LocalDate.of(2026, 3, 28), null, "[x] Read\n[x] Notes");

        StudyGoal stored = studyService.getTodayGoals().getFirst();
        assertTrue(stored.isAchieved());
        assertEquals(StudyGoal.GoalStatus.ACHIEVED, stored.getStatus());
        assertEquals(StudyGoal.AttemptOutcome.ACHIEVED, stored.getAttemptOutcome());
        assertTrue(stored.getCriteria().stream().allMatch(StudyGoal.Criterion::done));
        verify(googleDriveService).markLocalDbDirty();
        verify(googleDriveService).scheduleLocalCheckpoint(any());
    }

    @Test
    void detailsEditsPreserveTicksOnMissedAndDroppedGoals() {
        for (boolean dropped : List.of(false, true)) {
            StudyGoal goal = new StudyGoal("Locked checklist");
            goal.setDate(LocalDate.of(2026, 3, 28));
            goal.setDoneCriteria("[ ] Lap\n[x] Lap\n[x] Notes");
            goal.save();
            if (dropped) {
                assertTrue(studyService.dropGoal(goal.getId(), "Keep history"));
            } else {
                assertTrue(studyService.markGoalAttemptMissed(goal.getId(), goal.getAttemptId()));
            }

            assertTrue(studyService.updateStudyGoalDetails(goal.getId(), "Edited description", null,
                    "[x] Lap\nLap\nNotes\n[x] New criterion"));

            StudyGoal stored = StudyGoal.findById(goal.getId()).orElseThrow();
            assertEquals("Edited description", stored.getDescription());
            assertEquals(dropped ? StudyGoal.AttemptOutcome.DROPPED : StudyGoal.AttemptOutcome.MISSED,
                    stored.getAttemptOutcome());
            assertEquals(List.of(new StudyGoal.Criterion("Lap", false), new StudyGoal.Criterion("Lap", true),
                    new StudyGoal.Criterion("Notes", true), new StudyGoal.Criterion("New criterion", false)),
                    stored.getCriteria());
            assertFalse(stored.isAchieved());
        }
    }

    @Test
    void achievedChecklistNormalizationIsIdempotentAndDoesNotFlagLocalEdits() {
        StudyGoal achieved = new StudyGoal("Legacy achievement");
        achieved.setDate(LocalDate.of(2026, 3, 27));
        achieved.setDoneCriteria("[ ] Read\n[x] Notes\n[ ] Read");
        achieved.setAchieved(true);
        achieved.save();
        StudyGoal pending = new StudyGoal("Pending");
        pending.setDate(LocalDate.of(2026, 3, 28));
        pending.setDoneCriteria("[x] Read\n[ ] Notes");
        pending.save();
        StudyGoal missed = missedGoal("Missed", null, LocalDate.of(2026, 3, 27));
        jdbcTemplate.update("UPDATE study_goals SET done_criteria = ? WHERE id = ?", "[ ] Read", missed.getId());
        StudyGoal dropped = new StudyGoal("Dropped");
        dropped.setDate(LocalDate.of(2026, 3, 28));
        dropped.setDoneCriteria("[ ] Read");
        dropped.save();
        studyService.dropGoal(dropped.getId(), null);
        LocalDateTime outcomeAt = StudyGoal.findById(achieved.getId()).orElseThrow().getOutcomeAt();
        reset(googleDriveService);
        when(googleDriveService.saveLocally()).thenReturn(true);

        TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        transaction.executeWithoutResult(status -> {
            assertEquals(1, studyService.normalizeAchievedGoalChecklists());
            verify(googleDriveService, never()).saveLocally();
            verify(googleDriveService, never()).markLocalDbDirty();
        });

        StudyGoal stored = StudyGoal.findById(achieved.getId()).orElseThrow();
        assertTrue(stored.getCriteria().stream().allMatch(StudyGoal.Criterion::done));
        assertEquals(achieved.getAttemptId(), stored.getAttemptId());
        assertEquals(StudyGoal.AttemptOutcome.ACHIEVED, stored.getAttemptOutcome());
        assertEquals(outcomeAt, stored.getOutcomeAt());
        assertEquals(pending.getDoneCriteria(), StudyGoal.findById(pending.getId()).orElseThrow().getDoneCriteria());
        assertEquals("[ ] Read", StudyGoal.findById(missed.getId()).orElseThrow().getDoneCriteria());
        assertEquals(dropped.getDoneCriteria(), StudyGoal.findById(dropped.getId()).orElseThrow().getDoneCriteria());
        verify(googleDriveService).saveLocally();
        verify(googleDriveService, never()).markLocalDbDirty();

        reset(googleDriveService);
        assertEquals(0, studyService.normalizeAchievedGoalChecklists());
        verify(googleDriveService, never()).saveLocally();
        verify(googleDriveService, never()).markLocalDbDirty();
    }

    @Test
    void tickingTheLastCriterionAchievesTheCurrentAttempt() {
        studyService.addStudyGoal("Finish chapter 6", LocalDate.of(2026, 3, 28), "task-6", "Read\nExercises");
        StudyGoal goal = StudyGoal.findByTaskId("task-6").getFirst();

        studyService.setGoalCriterionDone(goal.getId(), 0, true);
        reset(googleDriveService);
        when(googleDriveService.saveLocally()).thenReturn(true);

        studyService.setGoalCriterionDone(goal.getId(), 1, true);

        StudyGoal achieved = StudyGoal.findById(goal.getId()).orElseThrow();
        assertTrue(achieved.isAchieved());
        assertEquals(StudyGoal.AttemptOutcome.ACHIEVED, achieved.getAttemptOutcome());
        assertTrue(achieved.getCriteria().stream().allMatch(StudyGoal.Criterion::done));
        verify(googleDriveService).markLocalDbDirty();
        verify(googleDriveService).scheduleLocalCheckpoint(any());
    }

    @Test
    void untickingACriterionReopensAnAchievedGoal() {
        studyService.addStudyGoal("Finish chapter 7", LocalDate.of(2026, 3, 28), "task-7", "Read\nExercises");
        StudyGoal goal = StudyGoal.findByTaskId("task-7").getFirst();
        studyService.setGoalCriterionDone(goal.getId(), 0, true);
        studyService.setGoalCriterionDone(goal.getId(), 1, true);
        assertTrue(StudyGoal.findById(goal.getId()).orElseThrow().isAchieved());

        studyService.setGoalCriterionDone(goal.getId(), 1, false);

        StudyGoal reopened = StudyGoal.findById(goal.getId()).orElseThrow();
        assertFalse(reopened.isAchieved());
        assertEquals(StudyGoal.AttemptOutcome.PENDING, reopened.getAttemptOutcome());
        assertEquals(StudyGoal.GoalStatus.ACTIVE, reopened.getStatus());

    }

    @Test
    void editingAPendingGoalRefusesAPastDate() {
        studyService.addStudyGoal("Read chapter", LocalDate.of(2026, 3, 28), "task-12");
        StudyGoal pending = StudyGoal.findByTaskId("task-12").getFirst();

        assertThrows(ValidationException.class, () -> studyService.updateStudyGoalDetails(
                pending.getId(), "Read chapter", LocalDate.of(2026, 3, 27), null));
        assertEquals(LocalDate.of(2026, 3, 28), StudyGoal.findById(pending.getId()).orElseThrow().getDate());
    }

    @Test
    void invalidCriterionIndexLeavesAnAchievedGoalAlone() {
        studyService.addStudyGoal("Finish chapter 8", LocalDate.of(2026, 3, 28), "task-8", "Read\nExercises");
        StudyGoal goal = StudyGoal.findByTaskId("task-8").getFirst();
        studyService.updateStudyGoalAchievement(goal.getId(), true, null);
        reset(googleDriveService);

        studyService.setGoalCriterionDone(goal.getId(), 99, true);

        StudyGoal stillAchieved = StudyGoal.findById(goal.getId()).orElseThrow();
        assertTrue(stillAchieved.isAchieved());
        assertTrue(stillAchieved.getCriteria().stream().allMatch(StudyGoal.Criterion::done));
        verify(googleDriveService, never()).markLocalDbDirty();
    }

    @Test
    void theGoalCheckboxTicksAndClearsTheWholeChecklist() {
        studyService.addStudyGoal("Finish chapter 10", LocalDate.of(2026, 3, 28), "task-10",
                "Read\nExercises\nSummary");
        StudyGoal goal = StudyGoal.findByTaskId("task-10").getFirst();
        studyService.setGoalCriterionDone(goal.getId(), 0, true);

        studyService.updateStudyGoalAchievement(goal.getId(), true, null);
        StudyGoal achieved = StudyGoal.findById(goal.getId()).orElseThrow();
        assertTrue(achieved.isAchieved());
        assertTrue(achieved.getCriteria().stream().allMatch(StudyGoal.Criterion::done));

        studyService.updateStudyGoalAchievement(goal.getId(), false, null);
        StudyGoal reopened = StudyGoal.findById(goal.getId()).orElseThrow();
        assertFalse(reopened.isAchieved());
        assertEquals(StudyGoal.AttemptOutcome.PENDING, reopened.getAttemptOutcome());
        assertTrue(reopened.getCriteria().stream().noneMatch(StudyGoal.Criterion::done));

        // Unticking a pending goal changes nothing, so partial ticks survive.
        studyService.setGoalCriterionDone(goal.getId(), 1, true);
        studyService.updateStudyGoalAchievement(goal.getId(), false, null);
        assertEquals(List.of(new StudyGoal.Criterion("Read", false), new StudyGoal.Criterion("Exercises", true),
                new StudyGoal.Criterion("Summary", false)),
                StudyGoal.findById(goal.getId()).orElseThrow().getCriteria());
    }

    @Test
    void untickingOneCriterionReopensButKeepsTheOtherTicks() {
        studyService.addStudyGoal("Finish chapter 11", LocalDate.of(2026, 3, 28), "task-11", "Read\nExercises");
        StudyGoal goal = StudyGoal.findByTaskId("task-11").getFirst();
        studyService.updateStudyGoalAchievement(goal.getId(), true, null);

        studyService.setGoalCriterionDone(goal.getId(), 0, false);

        StudyGoal reopened = StudyGoal.findById(goal.getId()).orElseThrow();
        assertFalse(reopened.isAchieved());
        assertEquals(List.of(new StudyGoal.Criterion("Read", false), new StudyGoal.Criterion("Exercises", true)),
                reopened.getCriteria());
    }

    @Test
    void checklistEditsKeepAchievementInStepWithTheChecklist() {
        LocalDate today = LocalDate.of(2026, 3, 28);
        studyService.addStudyGoal("Finish chapter 13", today, "task-13", "[x] Read\nExercises");
        StudyGoal goal = StudyGoal.findByTaskId("task-13").getFirst();

        // Removing the only open line completes the checklist, so the goal is achieved.
        assertTrue(studyService.updateStudyGoalDetails(goal.getId(), "Finish chapter 13", today, "Read"));
        assertTrue(StudyGoal.findById(goal.getId()).orElseThrow().isAchieved());

        // Adding an open line to today's achieved goal reopens it and keeps the earlier tick.
        assertTrue(studyService.updateStudyGoalDetails(goal.getId(), "Finish chapter 13", null, "Read\nSummary"));
        StudyGoal reopened = StudyGoal.findById(goal.getId()).orElseThrow();
        assertFalse(reopened.isAchieved());
        assertEquals(StudyGoal.AttemptOutcome.PENDING, reopened.getAttemptOutcome());
        assertEquals(List.of(new StudyGoal.Criterion("Read", true), new StudyGoal.Criterion("Summary", false)),
                reopened.getCriteria());
    }

    @Test
    void anEarlierDaysAchievedGoalStaysAchievedWhenItsChecklistGrows() {
        StudyGoal goal = new StudyGoal("Yesterday's reading");
        goal.setDate(LocalDate.of(2026, 3, 27));
        goal.setDoneCriteria("[ ] Read");
        goal.save();
        studyService.updateStudyGoalAchievement(goal.getId(), true, null);

        assertTrue(studyService.updateStudyGoalDetails(goal.getId(), "Yesterday's reading", null, "Read\nNotes"));

        StudyGoal stored = StudyGoal.findById(goal.getId()).orElseThrow();
        assertTrue(stored.isAchieved());
        assertEquals(StudyGoal.AttemptOutcome.ACHIEVED, stored.getAttemptOutcome());
        assertTrue(stored.getCriteria().stream().allMatch(StudyGoal.Criterion::done));
    }

    @Test
    void anEarlierDaysAchievedGoalCannotBeUntickedBackToPending() {
        StudyGoal goal = new StudyGoal("Yesterday's problems");
        goal.setDate(LocalDate.of(2026, 3, 27));
        goal.setDoneCriteria("[ ] Problem 1\n[ ] Problem 2");
        goal.save();
        studyService.updateStudyGoalAchievement(goal.getId(), true, null);
        reset(googleDriveService);

        studyService.setGoalCriterionDone(goal.getId(), 0, false);
        studyService.updateStudyGoalAchievement(goal.getId(), false, null);

        StudyGoal stored = StudyGoal.findById(goal.getId()).orElseThrow();
        assertTrue(stored.isAchieved());
        assertEquals(StudyGoal.AttemptOutcome.ACHIEVED, stored.getAttemptOutcome());
        assertTrue(stored.getCriteria().stream().allMatch(StudyGoal.Criterion::done));
        verify(googleDriveService, never()).markLocalDbDirty();
    }

    @Test
    void aMissedAttemptCannotBeAchievedOrTickedUntilItIsRetried() {
        StudyGoal missed = missedGoal("Missed reading", null, LocalDate.of(2026, 3, 27));
        jdbcTemplate.update("UPDATE study_goals SET done_criteria = ? WHERE id = ?", "[ ] Read\n[x] Notes",
                missed.getId());

        studyService.updateStudyGoalAchievement(missed.getId(), true, null);
        studyService.setGoalCriterionDone(missed.getId(), 0, true);

        StudyGoal stored = StudyGoal.findById(missed.getId()).orElseThrow();
        assertEquals(StudyGoal.AttemptOutcome.MISSED, stored.getAttemptOutcome());
        assertFalse(stored.isAchieved());
        assertEquals(List.of(new StudyGoal.Criterion("Read", false), new StudyGoal.Criterion("Notes", true)),
                stored.getCriteria());
    }

    @Test
    void retryingAGoalWhoseChecklistIsCompleteNeedsAChoice() {
        LocalDate today = LocalDate.of(2026, 3, 28);
        StudyGoal missed = completedMissedGoal("Missed reading");

        assertThrows(ValidationException.class, () -> studyService.planGoalAttempt(missed.getId(), today));
        assertThrows(ValidationException.class, () -> studyService.replanGoalForToday(missed.getId()));
        assertEquals(StudyGoal.AttemptOutcome.MISSED,
                StudyGoal.findById(missed.getId()).orElseThrow().getAttemptOutcome());

        assertTrue(studyService.replanGoalForToday(missed.getId(), StudyService.CompletedChecklist.START_OVER));
        StudyGoal restarted = StudyGoal.findById(missed.getId()).orElseThrow();
        assertEquals(StudyGoal.AttemptOutcome.PENDING, restarted.getAttemptOutcome());
        assertEquals(today, restarted.getDate());
        assertEquals(List.of(new StudyGoal.Criterion("Read", false)), restarted.getCriteria());
    }

    @Test
    void markingACompleteRetryDoneAchievesItTodayWhateverDateWasPicked() {
        LocalDate today = LocalDate.of(2026, 3, 28);
        StudyGoal missed = completedMissedGoal("Missed reading");

        assertTrue(studyService.planGoalAttempt(missed.getId(), today.plusDays(3),
                StudyService.CompletedChecklist.MARK_DONE));

        StudyGoal done = StudyGoal.findById(missed.getId()).orElseThrow();
        assertTrue(done.isAchieved());
        assertEquals(StudyGoal.AttemptOutcome.ACHIEVED, done.getAttemptOutcome());
        assertEquals(today, done.getDate());
        assertEquals(List.of(new StudyGoal.Criterion("Read", true)), done.getCriteria());
    }

    @Test
    void aChecklistChoiceIsIgnoredWhileLinesAreStillOpen() {
        StudyGoal missed = missedGoal("Missed reading", null, LocalDate.of(2026, 3, 27));
        jdbcTemplate.update("UPDATE study_goals SET done_criteria = ? WHERE id = ?", "[x] Read\n[ ] Notes",
                missed.getId());

        assertTrue(studyService.replanGoalForToday(missed.getId(), StudyService.CompletedChecklist.START_OVER));

        StudyGoal retry = StudyGoal.findById(missed.getId()).orElseThrow();
        assertEquals(StudyGoal.AttemptOutcome.PENDING, retry.getAttemptOutcome());
        assertEquals(List.of(new StudyGoal.Criterion("Read", true), new StudyGoal.Criterion("Notes", false)),
                retry.getCriteria());
    }

    @Test
    void reopeningADroppedGoalWithACompleteChecklistAsksTheSameChoice() {
        LocalDate today = LocalDate.of(2026, 3, 28);
        studyService.addStudyGoal("Dropped reading", today, "task-14", "[x] Read\nNotes");
        StudyGoal goal = StudyGoal.findByTaskId("task-14").getFirst();
        assertTrue(studyService.dropGoal(goal.getId(), null));
        assertTrue(studyService.updateStudyGoalDetails(goal.getId(), "Dropped reading", null, "Read"));
        assertTrue(StudyGoal.findById(goal.getId()).orElseThrow().isChecklistComplete());

        assertThrows(ValidationException.class, () -> studyService.reopenDroppedGoal(goal.getId(), today));
        assertTrue(studyService.reopenDroppedGoal(goal.getId(), today.plusDays(1),
                StudyService.CompletedChecklist.MARK_DONE));

        StudyGoal reopened = StudyGoal.findById(goal.getId()).orElseThrow();
        assertTrue(reopened.isAchieved());
        assertEquals(today, reopened.getDate());
    }

    @Test
    void completingATaskMarksTodaysPendingGoalsDoneAndDropsLaterOnesForItAndItsSubtasks() {
        LocalDate today = dateTimeService.getCurrentDate();
        Task parent = completionFamily();
        studyService.addStudyGoal("Read chapter", today, parent.getId(), "Read\nNotes");
        studyService.addStudyGoal("Revise", today.plusDays(2), "child", null);
        studyService.addStudyGoal("Done child work", today, "done-child", null);
        studyService.addStudyGoal("Other task", today, "other", null);
        StudyGoal missed = missedGoal("Yesterday", parent.getId(), today.minusDays(1));

        StudyService.PendingTaskGoals pending = studyService.previewPendingGoalsForCompletion(parent);
        assertEquals(List.of("Read chapter"), pending.today().stream().map(StudyGoal::getDescription).toList());
        assertEquals(List.of("Revise"), pending.later().stream().map(StudyGoal::getDescription).toList());

        complete(parent, StudyService.PendingGoalChoice.MARK_TODAY_DONE);

        StudyGoal read = goalNamed("Read chapter");
        assertTrue(read.isAchieved());
        assertTrue(read.isChecklistComplete());
        StudyGoal revise = goalNamed("Revise");
        assertTrue(revise.isDropped());
        assertEquals("Task completed", revise.getDropReason());
        assertEquals(StudyGoal.AttemptOutcome.PENDING, goalNamed("Done child work").getAttemptOutcome());
        assertEquals(StudyGoal.AttemptOutcome.PENDING, goalNamed("Other task").getAttemptOutcome());
        assertEquals(StudyGoal.AttemptOutcome.MISSED,
                StudyGoal.findById(missed.getId()).orElseThrow().getAttemptOutcome());
        for (String id : List.of("parent", "child")) {
            Task stored = Task.findById(id).orElseThrow();
            assertEquals(TaskStatus.COMPLETED, stored.getStatus(), id);
            assertEquals(today, stored.getCompletedAt(), id);
        }
    }

    @Test
    void completingATaskCanDropOrLeaveItsPendingGoals() {
        LocalDate today = dateTimeService.getCurrentDate();
        Task parent = completionFamily();
        studyService.addStudyGoal("Read chapter", today, parent.getId(), null);
        complete(parent, StudyService.PendingGoalChoice.DROP);
        StudyGoal dropped = goalNamed("Read chapter");
        assertTrue(dropped.isDropped());
        assertFalse(dropped.isAchieved());

        Task other = new Task("solo", "Solo", "", "Study", new TaskPriority(1), null, TaskStatus.OPEN, 0).save();
        studyService.addStudyGoal("Solo goal", today, other.getId(), null);
        complete(other, StudyService.PendingGoalChoice.LEAVE);
        assertEquals(StudyGoal.AttemptOutcome.PENDING, goalNamed("Solo goal").getAttemptOutcome());
        assertEquals(TaskStatus.COMPLETED, Task.findById("solo").orElseThrow().getStatus());
    }

    @Test
    void completingRefusesAPreviewFromAnEarlierDayAndChangesNothing() {
        LocalDate today = dateTimeService.getCurrentDate();
        Task parent = completionFamily();
        studyService.addStudyGoal("Read chapter", today, parent.getId(), null);
        studyService.addStudyGoal("Revise", today.plusDays(1), parent.getId(), null);
        StudyService.PendingTaskGoals shown = studyService.previewPendingGoalsForCompletion(parent);
        TaskStatus before = Task.findById("parent").orElseThrow().getStatus();

        // Past midnight "Revise" is today's goal: marking today's done would achieve it instead of dropping it.
        when(dateTimeService.getCurrentDate()).thenReturn(today.plusDays(1));
        assertThrows(ValidationException.class,
                () -> studyService.completeTask(parent, shown, StudyService.PendingGoalChoice.MARK_TODAY_DONE));

        assertEquals(StudyGoal.AttemptOutcome.PENDING, goalNamed("Revise").getAttemptOutcome());
        assertFalse(goalNamed("Revise").isDropped());
        assertEquals(before, Task.findById("parent").orElseThrow().getStatus());
        assertNotEquals(TaskStatus.COMPLETED, before);
        assertEquals(List.of("Revise"), studyService.previewPendingGoalsForCompletion(parent).today().stream()
                .map(StudyGoal::getDescription).toList());
    }

    @Test
    void completingTheLastUnfinishedSubtaskAlsoResolvesItsAutoCompletedParentsGoals() {
        LocalDate today = dateTimeService.getCurrentDate();
        Task parent = completionFamily();
        Task child = Task.findById("child").orElseThrow();
        studyService.addStudyGoal("Parent today", today, parent.getId(), null);
        studyService.addStudyGoal("Parent later", today.plusDays(3), parent.getId(), null);

        StudyService.PendingTaskGoals pending = studyService.previewPendingGoalsForCompletion(child);
        assertEquals("parent", pending.completedParent().getId());
        assertEquals(List.of("Parent today"), pending.today().stream().map(StudyGoal::getDescription).toList());
        assertEquals(List.of("Parent later"), pending.later().stream().map(StudyGoal::getDescription).toList());

        studyService.completeTask(child, pending, StudyService.PendingGoalChoice.MARK_TODAY_DONE);

        assertTrue(goalNamed("Parent today").isAchieved());
        assertTrue(goalNamed("Parent later").isDropped());
        assertEquals(TaskStatus.COMPLETED, Task.findById("parent").orElseThrow().getStatus());
    }

    @Test
    void aSubtaskThatDoesNotCompleteItsParentLeavesTheParentsGoalsOut() {
        LocalDate today = dateTimeService.getCurrentDate();
        Task parent = completionFamily();
        studyService.addStudyGoal("Parent today", today, parent.getId(), null);
        Task sibling = new Task("sibling", "Sibling", "", "Study", new TaskPriority(1), null, TaskStatus.OPEN, 0);
        sibling.setParentId(parent.getId());
        sibling.save();
        Task child = Task.findById("child").orElseThrow();
        assertNull(studyService.previewPendingGoalsForCompletion(child).completedParent());
        assertTrue(studyService.previewPendingGoalsForCompletion(child).isEmpty());

        // A recurring parent never auto-completes, even after its last subtask.
        Task.findById("sibling").orElseThrow().delete();
        Task recurringParent = Task.findById("parent").orElseThrow();
        recurringParent.setRecurringPattern("1:1");
        recurringParent.save();
        StudyService.PendingTaskGoals pending = studyService.previewPendingGoalsForCompletion(child);
        assertNull(pending.completedParent());
        assertTrue(pending.isEmpty());

        TaskStatus before = Task.findById("parent").orElseThrow().getStatus();
        studyService.completeTask(child, pending, StudyService.PendingGoalChoice.DROP);
        assertEquals(StudyGoal.AttemptOutcome.PENDING, goalNamed("Parent today").getAttemptOutcome());
        assertEquals(TaskStatus.COMPLETED, Task.findById("child").orElseThrow().getStatus());
        assertEquals(before, Task.findById("parent").orElseThrow().getStatus());
        assertNotEquals(TaskStatus.COMPLETED, before);
    }

    @Test
    void aFailedCompletionRollsBackItsGoalChangesAndFlagsNothing() {
        LocalDate today = dateTimeService.getCurrentDate();
        Task parent = completionFamily();
        studyService.addStudyGoal("Read chapter", today, parent.getId(), "Read\nNotes");
        studyService.addStudyGoal("Revise", today.plusDays(2), "child", null);
        Map<String, TaskStatus> before = new HashMap<>();
        List.of("parent", "child").forEach(id -> before.put(id, Task.findById(id).orElseThrow().getStatus()));
        reset(googleDriveService);

        // The task update runs, then fails, inside the same transaction as the goal changes.
        CategoryService categories = mock(CategoryService.class);
        when(categories.categoryExists("Study")).thenReturn(true);
        TaskService failingTasks = org.mockito.Mockito.spy(
                new TaskService(categories, googleDriveService, dateTimeService));
        org.mockito.Mockito.doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("disk full");
        }).when(failingTasks).updateTaskStatus(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
        TransactionProxyFactoryBean proxy = new TransactionProxyFactoryBean();
        proxy.setTarget(new StudyService(googleDriveService, dateTimeService, failingTasks));
        proxy.setTransactionManager(new DataSourceTransactionManager(dataSource));
        Properties attributes = new Properties();
        attributes.setProperty("*", "PROPAGATION_REQUIRED");
        proxy.setTransactionAttributes(attributes);
        proxy.afterPropertiesSet();
        StudyService transactional = (StudyService) proxy.getObject();

        StudyService.PendingTaskGoals pending = transactional.previewPendingGoalsForCompletion(parent);
        assertThrows(IllegalStateException.class,
                () -> transactional.completeTask(parent, pending, StudyService.PendingGoalChoice.MARK_TODAY_DONE));

        StudyGoal read = goalNamed("Read chapter");
        assertEquals(StudyGoal.AttemptOutcome.PENDING, read.getAttemptOutcome());
        assertFalse(read.isChecklistComplete());
        assertTrue(read.getCriteria().stream().noneMatch(StudyGoal.Criterion::done));
        StudyGoal revise = goalNamed("Revise");
        assertFalse(revise.isDropped());
        assertEquals(StudyGoal.AttemptOutcome.PENDING, revise.getAttemptOutcome());
        for (String id : List.of("parent", "child")) {
            Task stored = Task.findById(id).orElseThrow();
            assertEquals(before.get(id), stored.getStatus(), id);
            assertNotEquals(TaskStatus.COMPLETED, stored.getStatus(), id);
            assertNull(stored.getCompletedAt(), id);
        }
        verify(googleDriveService, never()).markLocalDbDirty();
        verify(googleDriveService, never()).saveLocally();
        verify(googleDriveService, never()).scheduleLocalCheckpoint(any());
    }

    private void complete(Task task, StudyService.PendingGoalChoice choice) {
        studyService.completeTask(task, studyService.previewPendingGoalsForCompletion(task), choice);
    }

    /** "parent" with an open "child" and an already completed "done-child". */
    private Task completionFamily() {
        LocalDate today = dateTimeService.getCurrentDate();
        Task parent = new Task("parent", "Parent", "", "Study", new TaskPriority(1), today.plusDays(5),
                TaskStatus.OPEN, 0).save();
        Task child = new Task("child", "Child", "", "Study", new TaskPriority(1), null, TaskStatus.OPEN, 0);
        child.setParentId(parent.getId());
        child.save();
        Task doneChild = new Task("done-child", "Done child", "", "Study", new TaskPriority(1), null,
                TaskStatus.COMPLETED, 0);
        doneChild.setParentId(parent.getId());
        doneChild.setCompletedAt(today.minusDays(3));
        doneChild.save();
        new Task("other", "Other", "", "Study", new TaskPriority(1), null, TaskStatus.OPEN, 0).save();
        return parent;
    }

    private static StudyGoal goalNamed(String description) {
        return StudyGoal.findAll().stream().filter(goal -> description.equals(goal.getDescription()))
                .findFirst().orElseThrow();
    }

    /** A missed goal whose only open line was edited away, as the checklist rule then leaves it. */
    private StudyGoal completedMissedGoal(final String description) {
        StudyGoal missed = missedGoal(description, null, LocalDate.of(2026, 3, 27));
        jdbcTemplate.update("UPDATE study_goals SET done_criteria = ? WHERE id = ?", "[x] Read\n[ ] Notes",
                missed.getId());
        assertTrue(studyService.updateStudyGoalDetails(missed.getId(), description, null, "Read"));
        StudyGoal stored = StudyGoal.findById(missed.getId()).orElseThrow();
        assertEquals(StudyGoal.AttemptOutcome.MISSED, stored.getAttemptOutcome());
        assertTrue(stored.isChecklistComplete());
        return stored;
    }

    @Test
    void duplicateChecklistLinesKeepTheirOwnTicks() {
        studyService.addStudyGoal("Two laps", LocalDate.of(2026, 3, 28), "task-9", "Lap\nLap");
        StudyGoal goal = StudyGoal.findByTaskId("task-9").getFirst();
        studyService.setGoalCriterionDone(goal.getId(), 1, true);

        assertTrue(studyService.updateStudyGoalDetails(goal.getId(), "Two laps, renamed",
                LocalDate.of(2026, 3, 28), "Lap\nLap"));

        assertEquals(List.of(new StudyGoal.Criterion("Lap", false), new StudyGoal.Criterion("Lap", true)),
                StudyGoal.findById(goal.getId()).orElseThrow().getCriteria());

        // an explicit "[x]" on the first line must not hand its previous tick to the second
        studyService.setGoalCriterionDone(goal.getId(), 0, true);
        studyService.setGoalCriterionDone(goal.getId(), 1, false);
        assertTrue(studyService.updateStudyGoalDetails(goal.getId(), "Two laps, renamed",
                LocalDate.of(2026, 3, 28), "[x] Lap\nLap"));
        assertEquals(List.of(new StudyGoal.Criterion("Lap", true), new StudyGoal.Criterion("Lap", false)),
                StudyGoal.findById(goal.getId()).orElseThrow().getCriteria());
    }

    @Test
    void getActiveSessionFindsSessionThatStartedPreviousDay() {
        LocalDate sessionDate = LocalDate.of(2026, 3, 27);
        LocalDateTime startTime = LocalDateTime.of(2026, 3, 27, 23, 50);
        LocalDateTime lastUpdate = LocalDateTime.of(2026, 3, 28, 0, 10);

        jdbcTemplate.update("""
                INSERT INTO study_sessions (
                    id, date, start_time, end_time, duration_minutes, completed, focus_level,
                    confidence_level, notes, session_text, is_active, last_update_time,
                    current_elapsed_minutes, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """,
                "overnight-session", sessionDate, startTime, null, 20, false,
                3, 3, "Still running", "Overnight notes", true, lastUpdate, 20);

        StudySession restored = studyService.getActiveSession().orElseThrow();

        assertEquals("overnight-session", restored.getId());
        assertEquals(sessionDate, restored.getDate());
        assertEquals(startTime, restored.getStartTime());
        assertTrue(restored.isActive());
        assertFalse(restored.isCompleted());
    }

    @Test
    void readingGoalsDoesNotSweepWhileTheSweepIsHeld() {
        StudyGoal goal = new StudyGoal("Overdue while Drive is checked");
        goal.setDate(LocalDate.of(2026, 3, 27));
        goal.save();

        studyService.holdOverdueSweep();
        studyService.getAllGoalsForDate(LocalDate.of(2026, 3, 27));
        assertEquals(StudyGoal.AttemptOutcome.PENDING,
                StudyGoal.findById(goal.getId()).orElseThrow().getAttemptOutcome());

        studyService.releaseOverdueSweep();
        studyService.getAllGoalsForDate(LocalDate.of(2026, 3, 27));
        assertEquals(StudyGoal.AttemptOutcome.MISSED,
                StudyGoal.findById(goal.getId()).orElseThrow().getAttemptOutcome());
    }

    @Test
    void theOverdueGoalSweepSavesWithoutFlaggingUnsavedChanges() {
        StudyGoal goal = new StudyGoal("Swept on startup");
        goal.setDate(LocalDate.of(2026, 3, 27));
        goal.save();

        reset(googleDriveService);
        when(googleDriveService.saveLocally()).thenReturn(true);

        assertEquals(1, studyService.processAllDelayedGoals().missedAttempts());

        // The sweep is derived maintenance: every machine recomputes it on
        // startup. Flagging it makes simply opening the app look like unsaved
        // local edits, which raises a phantom conflict against a Drive copy
        // that is genuinely ahead.
        verify(googleDriveService).saveLocally();
        verify(googleDriveService, never()).markLocalDbDirty();
    }

    @Test
    void offDaysCanBeMarkedLabelledAndCleared() {
        LocalDate holiday = LocalDate.of(2026, 3, 26);
        LocalDate unlabelled = LocalDate.of(2026, 3, 27);

        studyService.markOffDay(holiday, "Easter");
        studyService.markOffDay(unlabelled, null);

        assertEquals("Easter", studyService.getOffDayLabel(holiday).orElseThrow());
        assertEquals(OffDay.DEFAULT_LABEL, studyService.getOffDayLabel(unlabelled).orElseThrow());
        assertTrue(studyService.getOffDayLabel(LocalDate.of(2026, 3, 28)).isEmpty());

        assertEquals(2, studyService.getOffDays(LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31)).size());

        // Re-marking replaces the label rather than adding a second row.
        studyService.markOffDay(holiday, "Easter Monday");
        assertEquals("Easter Monday", studyService.getOffDayLabel(holiday).orElseThrow());

        assertTrue(studyService.clearOffDay(holiday));
        assertFalse(studyService.clearOffDay(holiday));
        assertTrue(studyService.getOffDayLabel(holiday).isEmpty());
    }

    @Test
    void updateAndCompleteTaskRollsBackFieldEditsWhenCompletionFailsInsideTransaction() {
        LocalDate today = dateTimeService.getCurrentDate();
        Task task = new Task("tx-task", "Original title", "", "Study", new TaskPriority(2),
                today.plusDays(2), TaskStatus.OPEN, 0).save();
        studyService.addStudyGoal("Pending goal", today, task.getId());
        Task beforeCall = Task.findById(task.getId()).orElseThrow();
        TaskStatus statusBefore = beforeCall.getStatus();

        CategoryService categories = mock(CategoryService.class);
        when(categories.categoryExists("Study")).thenReturn(true);
        TaskService failingTasks = org.mockito.Mockito.spy(
                new TaskService(categories, googleDriveService, dateTimeService));
        org.mockito.Mockito.doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("simulated failure during completion");
        }).when(failingTasks).updateTaskStatus(any(), any());

        TransactionProxyFactoryBean proxy = new TransactionProxyFactoryBean();
        proxy.setTarget(new StudyService(googleDriveService, dateTimeService, failingTasks));
        proxy.setTransactionManager(new DataSourceTransactionManager(dataSource));
        Properties attributes = new Properties();
        attributes.setProperty("*", "PROPAGATION_REQUIRED");
        proxy.setTransactionAttributes(attributes);
        proxy.afterPropertiesSet();
        StudyService transactional = (StudyService) proxy.getObject();

        StudyService.PendingTaskGoals pending = transactional.previewPendingGoalsForCompletion(beforeCall);
        TaskUpdate rename = new TaskUpdate("Renamed title", "", "Study", new TaskPriority(2),
                today.plusDays(2), null, null, null, null, "", "", null, "", null, null);

        assertThrows(IllegalStateException.class, () -> transactional.updateAndCompleteTask(
                beforeCall, rename, pending, StudyService.PendingGoalChoice.MARK_TODAY_DONE));

        Task reloaded = Task.findById(task.getId()).orElseThrow();
        assertEquals("Original title", reloaded.getTitle(),
                "Field edits made before completion failure must roll back atomically");
        assertEquals(statusBefore, reloaded.getStatus());
        StudyGoal reloadedGoal = studyService.getGoalsForDate(today).getFirst();
        assertEquals(StudyGoal.AttemptOutcome.PENDING, reloadedGoal.getAttemptOutcome());
    }

    @Test
    void saveActiveSessionTextDoesNotWriteDurationMinutesOrResurrectDeletedSession() {
        StudySession active = studyService.startStudySession();
        active.setStartTime(LocalDateTime.now().minusMinutes(25));
        active.save();

        studyService.saveActiveSessionText(active, "Working on chapter 4");

        StudySession saved = StudySession.findById(active.getId()).orElseThrow();
        assertEquals("Working on chapter 4", saved.getSessionText());
        assertEquals(0, saved.getDurationMinutes(),
                "Autosaving live notes on an active session must not persist partial duration_minutes");

        studyService.deleteStudySession(active.getId());
        assertTrue(StudySession.findById(active.getId()).isEmpty());

        studyService.saveActiveSessionText(active, "Stale autosave after deletion");
        assertTrue(StudySession.findById(active.getId()).isEmpty(),
                "Saving notes for a deleted session must not resurrect it via MERGE");

        assertThrows(ValidationException.class,
                () -> studyService.endStudySession(active, new StudySessionEnd(4, "Late end")));
        assertTrue(StudySession.findById(active.getId()).isEmpty(),
                "Ending a deleted session must not resurrect it via MERGE");
    }

    @Test
    void rolledBackOverdueSweepDoesNotHideOverdueAttemptsFromSubsequentReads() {
        LocalDate today = dateTimeService.getCurrentDate();
        LocalDate yesterday = today.minusDays(1);
        StudyGoal overdue = new StudyGoal("Yesterday pending goal");
        overdue.setDate(yesterday);
        overdue.save();

        DataSourceTransactionManager txManager = new DataSourceTransactionManager(dataSource);
        TransactionTemplate txTemplate = new TransactionTemplate(txManager);
        txTemplate.executeWithoutResult(status -> {
            studyService.getGoalsForDate(today);
            status.setRollbackOnly();
        });

        // After rollback, the attempt is still PENDING in H2; the next read must still sweep it to MISSED.
        assertEquals(StudyGoal.AttemptOutcome.PENDING,
                StudyGoal.findById(overdue.getId()).orElseThrow().getAttemptOutcome());

        studyService.getGoalsForDate(today);
        assertEquals(StudyGoal.AttemptOutcome.MISSED,
                StudyGoal.findById(overdue.getId()).orElseThrow().getAttemptOutcome());
    }

    private void createOffDaysTable() {
        jdbcTemplate.execute("""
                CREATE TABLE off_days (
                    date DATE PRIMARY KEY,
                    label VARCHAR(255),
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
                """);
    }

    private void createStudySessionsTable() {
        jdbcTemplate.execute("""
                CREATE TABLE study_sessions (
                    id VARCHAR(50) PRIMARY KEY,
                    date DATE NOT NULL,
                    start_time TIMESTAMP,
                    end_time TIMESTAMP,
                    duration_minutes INTEGER DEFAULT 0,
                    completed BOOLEAN DEFAULT FALSE,
                    focus_level INTEGER DEFAULT 3,
                    confidence_level INTEGER DEFAULT 3,
                    notes TEXT,
                    subject VARCHAR(255),
                    topic VARCHAR(255),
                    location VARCHAR(255),
                    outcome_expected TEXT,
                    actual_work TEXT,
                    what_helped TEXT,
                    what_distracted TEXT,
                    improvement_note TEXT,
                    points_earned INTEGER DEFAULT 0,
                    session_text TEXT,
                    goal_id VARCHAR(50),
                    task_id VARCHAR(50),
                    is_active BOOLEAN DEFAULT FALSE,
                    last_update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                    current_elapsed_minutes INTEGER DEFAULT 0,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                    FOREIGN KEY (goal_id) REFERENCES study_goals(id) ON DELETE SET NULL,
                    FOREIGN KEY (task_id) REFERENCES tasks(id) ON DELETE SET NULL
                )
                """);
    }

    private void createTasksTable() {
        jdbcTemplate.execute("""
                CREATE TABLE tasks (
                    id VARCHAR(50) PRIMARY KEY,
                    title VARCHAR(255) NOT NULL,
                    description TEXT,
                    category VARCHAR(100),
                    priority INTEGER DEFAULT 1,
                    deadline DATE,
                    status VARCHAR(20) DEFAULT 'OPEN',
                    points INTEGER DEFAULT 0,
                    recurring_pattern VARCHAR(100),
                    start_date DATE,
                    recurrence_end_date DATE,
                    completed_at DATE,
                    resume_on DATE,
                    remind_days_before INTEGER,
                    done_criteria TEXT,
                    parent_id VARCHAR(50) REFERENCES tasks(id),
                    estimated_hours INTEGER,
                    notes TEXT,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
                """);
    }

    private void createStudyGoalsTable() {
        jdbcTemplate.execute("""
                CREATE TABLE study_goals (
                    id VARCHAR(50) PRIMARY KEY,
                    date DATE NOT NULL,
                    description TEXT NOT NULL,
                    achieved BOOLEAN DEFAULT FALSE,
                    reason_if_not_achieved TEXT,
                    days_delayed INTEGER DEFAULT 0,
                    is_delayed BOOLEAN DEFAULT FALSE,
                    points_deducted INTEGER DEFAULT 0,
                    task_id VARCHAR(50),
                    replanned_for_date DATE,
                    failed BOOLEAN DEFAULT FALSE,
                    status VARCHAR(20) DEFAULT 'ACTIVE',
                    abandoned_explicitly BOOLEAN DEFAULT FALSE,
                    achieved_attempt_id VARCHAR(50),
                    drop_reason TEXT,
                    done_criteria TEXT,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
                """);
        jdbcTemplate.execute("""
                CREATE TABLE study_goal_attempts (
                    id VARCHAR(50) PRIMARY KEY,
                    goal_id VARCHAR(50) NOT NULL,
                    planned_for_date DATE NOT NULL,
                    replanned_from_attempt_id VARCHAR(50),
                    outcome VARCHAR(20) DEFAULT 'PENDING',
                    reason_if_not_achieved TEXT,
                    outcome_at TIMESTAMP,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
                """);
    }

    private StudyGoal missedGoal(final String description, final String taskId, final LocalDate date) {
        StudyGoal goal = new StudyGoal(description);
        goal.setTaskId(taskId);
        goal.setDate(date);
        goal.save();
        jdbcTemplate.update("""
                UPDATE study_goal_attempts
                SET outcome = 'MISSED', outcome_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP
                WHERE goal_id = ?
                """, goal.getId());
        return StudyGoal.findById(goal.getId()).orElseThrow();
    }

    private Task recurringMondayTask(final String taskId, final LocalDate startDate) {
        Task task = new Task(taskId, "Recurring task", "", "Study", new TaskPriority(3),
                null, TaskStatus.OPEN, 0, "1:1", startDate);
        return task.save();
    }

    private List<String> missedTaskIdsFor(final LocalDate today) {
        return taskService.getMissedRecurringOccurrences(today).stream()
                .map(occurrence -> occurrence.task().getId())
                .toList();
    }
}
