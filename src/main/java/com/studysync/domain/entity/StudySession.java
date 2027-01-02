
package com.studysync.domain.entity;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Domain entity representing a study session in the StudySync system.
 * Uses Active Record pattern - handles its own database operations.
 */
public class StudySession {
    
    private static final Logger logger = LoggerFactory.getLogger(StudySession.class);
    private static JdbcTemplate jdbcTemplate;

    /** Minutes past which a single session stops earning more points. */
    public static final int MAX_SCORED_MINUTES = 240;

    /** Added for actually finishing a session rather than abandoning it. */
    public static final int COMPLETION_BONUS = 10;


    private String id;
    private LocalDate date;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private int durationMinutes;
    private boolean completed;
    private int focusLevel;
    private int confidenceLevel;
    private String notes;
    private String subject;
    private String topic;
    private String location;
    private String outcomeExpected;
    private String actualWork;
    private String whatHelped;
    private String whatDistracted;
    private String improvementNote;
    private int pointsEarned;
    private String sessionText;

    /** Optional links to the goal/task this session works on. */
    private String goalId;
    private String taskId;

    // Real-time tracking fields
    private boolean isActive;
    private LocalDateTime lastUpdateTime;
    private int currentElapsedMinutes;
    
    public static void setJdbcTemplate(JdbcTemplate template) {
        jdbcTemplate = template;
    }

    // Default constructor
    public StudySession() {
        this.id = UUID.randomUUID().toString();
        this.date = LocalDate.now();
        this.completed = false;
        this.pointsEarned = 0;
        this.focusLevel = 3;
        this.confidenceLevel = 3;
        this.isActive = false;
        this.currentElapsedMinutes = 0;
        this.lastUpdateTime = LocalDateTime.now();
    }

    // Full constructor
    public StudySession(String id, LocalDate date, LocalDateTime startTime, LocalDateTime endTime,
                       int durationMinutes, boolean completed, int focusLevel, int confidenceLevel,
                       String notes, String subject, String topic, String location,
                       String outcomeExpected, String actualWork, String whatHelped,
                       String whatDistracted, String improvementNote, int pointsEarned, String sessionText) {
        this.id = id != null ? id : UUID.randomUUID().toString();
        this.date = date != null ? date : LocalDate.now();
        this.startTime = startTime;
        this.endTime = endTime;
        this.durationMinutes = durationMinutes;
        this.completed = completed;
        this.focusLevel = focusLevel;
        this.confidenceLevel = confidenceLevel;
        this.notes = notes;
        this.subject = subject;
        this.topic = topic;
        this.location = location;
        this.outcomeExpected = outcomeExpected;
        this.actualWork = actualWork;
        this.whatHelped = whatHelped;
        this.whatDistracted = whatDistracted;
        this.improvementNote = improvementNote;
        this.pointsEarned = pointsEarned;
        this.sessionText = sessionText;
        this.isActive = false;
        this.currentElapsedMinutes = 0;
        this.lastUpdateTime = LocalDateTime.now();

        // Validation
        Objects.requireNonNull(this.id, "id cannot be null");
        Objects.requireNonNull(this.date, "date cannot be null");
        if (this.focusLevel < 1 || this.focusLevel > 5) {
            throw new IllegalArgumentException("Focus level must be between 1 and 5");
        }
        if (this.confidenceLevel < 1 || this.confidenceLevel > 5) {
            throw new IllegalArgumentException("Confidence level must be between 1 and 5");
        }
    }

    // ==============================================================
    // DATABASE OPERATIONS (Active Record Pattern)
    // ==============================================================
    
    /**
     * Save this study session to the database (insert or update).
     */
    public void save() {
        if (jdbcTemplate == null) {
            throw new IllegalStateException("JdbcTemplate not initialized. Make sure Spring context is loaded.");
        }
        
        String sql = """
            MERGE INTO study_sessions (id, date, start_time, end_time, duration_minutes, completed,
                                      focus_level, confidence_level, notes, subject, topic, location,
                                      outcome_expected, actual_work, what_helped, what_distracted,
                                      improvement_note, points_earned, session_text, goal_id, task_id,
                                      is_active, last_update_time, current_elapsed_minutes, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP)
            """;
        try {
            executeSaveMerge(sql);
        } catch (DataIntegrityViolationException e) {
            if (this.goalId == null && this.taskId == null) {
                throw e;
            }
            // A linked goal/task was deleted while this session was held in
            // memory (the DB row's FK was SET NULL, but this instance still
            // carries the stale id). Drop only the dead link and retry rather
            // than fail — otherwise an active session could never be ended.
            logger.warn("Session {} link target no longer exists; dropping dead link ({})",
                    this.id, e.getMessage());
            if (this.goalId != null && !rowExists("study_goals", this.goalId)) {
                this.goalId = null;
            }
            if (this.taskId != null && !rowExists("tasks", this.taskId)) {
                this.taskId = null;
            }
            executeSaveMerge(sql);
        }

        logger.debug("Study session saved: {}", this.id);
    }

    private static boolean rowExists(String table, String id) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE id = ?", Integer.class, id);
        return count != null && count > 0;
    }

    private void executeSaveMerge(String sql) {
        jdbcTemplate.update(sql,
            this.id, this.date, this.startTime, this.endTime,
            this.durationMinutes, this.completed, this.focusLevel,
            this.confidenceLevel, this.notes, this.subject,
            this.topic, this.location, this.outcomeExpected,
            this.actualWork, this.whatHelped, this.whatDistracted,
            this.improvementNote, this.pointsEarned, this.sessionText,
            this.goalId, this.taskId,
            this.isActive, this.lastUpdateTime, this.currentElapsedMinutes
        );
    }
    
    /**
     * Delete this study session from the database.
     */
    public boolean delete() {
        if (jdbcTemplate == null || this.id == null) {
            return false;
        }
        
        String sql = "DELETE FROM study_sessions WHERE id = ?";
        int rowsAffected = jdbcTemplate.update(sql, this.id);
        boolean deleted = rowsAffected > 0;
        
        if (deleted) {
            logger.info("Study session deleted: {}", this.id);
        } else {
            logger.warn("Study session not found for deletion: {}", this.id);
        }
        
        return deleted;
    }
    
    // ==============================================================
    // STATIC QUERY METHODS
    // ==============================================================
    
    /**
     * Get all study sessions ordered by date and time (most recent first).
     */
    public static List<StudySession> findAll() {
        if (jdbcTemplate == null) {
            throw new IllegalStateException("JdbcTemplate not initialized");
        }
        
        String sql = "SELECT * FROM study_sessions ORDER BY date DESC, start_time DESC";
        List<StudySession> sessions = jdbcTemplate.query(sql, getRowMapper());
        logger.debug("Retrieved {} study sessions", sessions.size());
        return sessions;
    }
    
    /**
     * Get study sessions for a specific date.
     */
    public static List<StudySession> findByDate(LocalDate date) {
        if (jdbcTemplate == null) {
            throw new IllegalStateException("JdbcTemplate not initialized");
        }
        
        String sql = "SELECT * FROM study_sessions WHERE date = ? ORDER BY start_time DESC";
        List<StudySession> sessions = jdbcTemplate.query(sql, getRowMapper(), date);
        logger.debug("Retrieved {} study sessions for date: {}", sessions.size(), date);
        return sessions;
    }
    
    /**
     * Number of sessions linked to a goal across all attempts, including active
     * and incomplete sessions, regardless of whether the goal was achieved.
     */
    public static long countByGoalId(String goalId) {
        if (jdbcTemplate == null || goalId == null) {
            return 0;
        }
        Long count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM study_sessions WHERE goal_id = ?", Long.class, goalId);
        return count != null ? count : 0;
    }

    /**
     * Batched session counts for a set of goal IDs — one query instead of one per goal card.
     * Goals with zero linked sessions are omitted from the returned map.
     */
    public static Map<String, Long> countByGoalIds(Collection<String> goalIds) {
        if (jdbcTemplate == null || goalIds == null || goalIds.isEmpty()) {
            return Map.of();
        }
        List<String> distinct = goalIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
        if (distinct.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", Collections.nCopies(distinct.size(), "?"));
        String sql = "SELECT goal_id, COUNT(*) AS session_count FROM study_sessions"
                + " WHERE goal_id IN (" + placeholders + ") GROUP BY goal_id";
        Map<String, Long> counts = new HashMap<>();
        jdbcTemplate.query(sql, (rs, rowNum) -> {
            counts.put(rs.getString("goal_id"), rs.getLong("session_count"));
            return null;
        }, distinct.toArray());
        return counts;
    }

    /**
     * Find a study session by its ID.
     */
    public static Optional<StudySession> findById(String id) {
        if (jdbcTemplate == null || id == null) {
            return Optional.empty();
        }
        
        String sql = "SELECT * FROM study_sessions WHERE id = ?";
        try {
            StudySession session = jdbcTemplate.queryForObject(sql, getRowMapper(), id);
            return Optional.ofNullable(session);
        } catch (Exception e) {
            logger.debug("Study session not found: {}", id);
            return Optional.empty();
        }
    }

    /**
     * Returns the most recently started active session across all dates.
     */
    public static Optional<StudySession> findActiveSession() {
        if (jdbcTemplate == null) {
            throw new IllegalStateException("JdbcTemplate not initialized");
        }

        String sql = """
                SELECT * FROM study_sessions
                WHERE completed = FALSE AND is_active = TRUE
                ORDER BY start_time DESC
                LIMIT 1
                """;
        try {
            StudySession session = jdbcTemplate.queryForObject(sql, getRowMapper());
            return Optional.ofNullable(session);
        } catch (Exception e) {
            return Optional.empty();
        }
    }
    
    /**
     * Get sessions in date range.
     */
    public static List<StudySession> findInDateRange(LocalDate startDate, LocalDate endDate) {
        if (jdbcTemplate == null) {
            throw new IllegalStateException("JdbcTemplate not initialized");
        }
        
        String sql = "SELECT * FROM study_sessions WHERE date BETWEEN ? AND ? ORDER BY date DESC, start_time DESC";
        return jdbcTemplate.query(sql, getRowMapper(), startDate, endDate);
    }
    
    /**
     * Get recent study sessions.
     */
    public static List<StudySession> findRecent(int days) {
        if (jdbcTemplate == null) {
            throw new IllegalStateException("JdbcTemplate not initialized");
        }
        
        LocalDate cutoffDate = LocalDate.now().minusDays(days);
        String sql = "SELECT * FROM study_sessions WHERE date >= ? ORDER BY date DESC, start_time DESC";
        return jdbcTemplate.query(sql, getRowMapper(), cutoffDate);
    }
    
    /**
     * Delete a study session by ID (static method).
     */
    public static boolean deleteById(String sessionId) {
        if (jdbcTemplate == null || sessionId == null) {
            return false;
        }
        
        String sql = "DELETE FROM study_sessions WHERE id = ?";
        int rowsAffected = jdbcTemplate.update(sql, sessionId);
        boolean deleted = rowsAffected > 0;
        
        if (deleted) {
            logger.info("Study session deleted: {}", sessionId);
        } else {
            logger.warn("Study session not found for deletion: {}", sessionId);
        }
        
        return deleted;
    }
    
    /**
     * RowMapper for converting database rows to StudySession objects.
     */
    private static RowMapper<StudySession> getRowMapper() {
        return (rs, rowNum) -> {
            StudySession session = new StudySession(
                rs.getString("id"),
                rs.getObject("date", LocalDate.class),
                rs.getObject("start_time", LocalDateTime.class),
                rs.getObject("end_time", LocalDateTime.class),
                rs.getInt("duration_minutes"),
                rs.getBoolean("completed"),
                rs.getInt("focus_level"),
                rs.getInt("confidence_level"),
                rs.getString("notes"),
                rs.getString("subject"),
                rs.getString("topic"),
                rs.getString("location"),
                rs.getString("outcome_expected"),
                rs.getString("actual_work"),
                rs.getString("what_helped"),
                rs.getString("what_distracted"),
                rs.getString("improvement_note"),
                rs.getInt("points_earned"),
                rs.getString("session_text")
            );
            session.setGoalId(rs.getString("goal_id"));
            session.setTaskId(rs.getString("task_id"));
            session.setActive(rs.getBoolean("is_active"));
            session.setLastUpdateTime(rs.getObject("last_update_time", LocalDateTime.class));
            session.setCurrentElapsedMinutes(rs.getInt("current_elapsed_minutes"));
            return session;
        };
    }

    // Business logic methods
    public void startSession() {
        this.startTime = LocalDateTime.now();
        this.date = this.startTime.toLocalDate();
        this.isActive = true;
        this.lastUpdateTime = LocalDateTime.now();
        this.currentElapsedMinutes = 0;
    }

    public void endSession() {
        this.endTime = LocalDateTime.now();
        this.isActive = false;
        if (this.startTime != null) {
            this.durationMinutes = (int) Duration.between(this.startTime, this.endTime).toMinutes();
        }
        this.completed = true;
        calculateAndSetPoints();
    }

    /**
     * Ends the session with the user's rating and saves it. If the save fails the
     * session is left running, as its row still is: callers keep showing this
     * object, so it must not claim an end that was never stored.
     */
    public void endAndSave(int focusLevel, String notes) {
        int previousFocus = this.focusLevel;
        String previousNotes = this.notes;
        LocalDateTime previousEnd = this.endTime;
        boolean previousActive = this.isActive;
        int previousDuration = this.durationMinutes;
        boolean previousCompleted = this.completed;
        int previousPoints = this.pointsEarned;
        try {
            setFocusLevel(focusLevel);
            setNotes(notes);
            endSession();
            save();
        } catch (RuntimeException e) {
            this.focusLevel = previousFocus;
            this.notes = previousNotes;
            this.endTime = previousEnd;
            this.isActive = previousActive;
            this.durationMinutes = previousDuration;
            this.completed = previousCompleted;
            this.pointsEarned = previousPoints;
            throw e;
        }
    }



    public void updateRealTimeProgress() {
        if (this.isActive && this.startTime != null) {
            this.currentElapsedMinutes = (int) Duration.between(this.startTime, LocalDateTime.now()).toMinutes();
            this.durationMinutes = this.currentElapsedMinutes;
            this.lastUpdateTime = LocalDateTime.now();
        }
    }

    public int getCurrentElapsedMinutes() {
        if (this.isActive && this.startTime != null) {
            return (int) Duration.between(this.startTime, LocalDateTime.now()).toMinutes();
        }
        return this.currentElapsedMinutes;
    }

    /**
     * Points for a study session: time studied, scaled by how focused it was.
     *
     * <p>Time sets the size of the reward and focus scales it, so a long
     * average session can never be worth less than a short self-flattered one.
     * Time is capped at four hours per session, past which extra minutes say
     * more about forgetting to stop the timer than about studying.</p>
     *
     * <p>Kept in integer arithmetic on purpose: the startup migration in
     * schema.sql recomputes the same value in SQL, and a floating-point
     * version rounds differently on exact halves.</p>
     *
     * @param durationMinutes minutes studied
     * @param focusLevel self-rated focus, 1-5 (anything else scores as neutral)
     * @param completed whether the session was finished rather than abandoned
     * @return points earned, never negative
     */
    public static int calculatePoints(int durationMinutes, int focusLevel, boolean completed) {
        return calculatePoints(durationMinutes, focusLevel, completed, false);
    }

    /**
     * Same formula as {@link #calculatePoints(int, int, boolean)}, returning {@code 0} while a
     * session is still active/running so in-progress work never earns partial points before ending.
     */
    public static int calculatePoints(int durationMinutes, int focusLevel, boolean completed, boolean active) {
        if (active) {
            return 0;
        }
        int base = Math.min(Math.max(durationMinutes, 0), MAX_SCORED_MINUTES) / 2;

        // Percentages, not doubles, so the SQL migration can mirror this exactly.
        int qualityPercent = switch (focusLevel) {
            case 1 -> 40;
            case 2 -> 70;
            case 4 -> 120;
            case 5 -> 140;
            default -> 100;
        };

        return (base * qualityPercent + 50) / 100 + (completed ? COMPLETION_BONUS : 0);
    }

    public void calculateAndSetPoints() {
        this.pointsEarned = calculatePoints(this.durationMinutes, this.focusLevel, this.completed, this.isActive);
    }

    public void updateFocusLevel(int newFocusLevel) {
        if (newFocusLevel >= 1 && newFocusLevel <= 5) {
            this.focusLevel = newFocusLevel;
            this.lastUpdateTime = LocalDateTime.now();
            if (this.completed) {
                calculateAndSetPoints();
            }
        }
    }

    public void updateConfidenceLevel(int newConfidenceLevel) {
        if (newConfidenceLevel >= 1 && newConfidenceLevel <= 5) {
            this.confidenceLevel = newConfidenceLevel;
            this.lastUpdateTime = LocalDateTime.now();
            if (this.completed) {
                calculateAndSetPoints();
            }
        }
    }

    // Getters and setters
    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public LocalDate getDate() { return date; }
    public void setDate(LocalDate date) { this.date = date; }

    public LocalDateTime getStartTime() { return startTime; }
    public void setStartTime(LocalDateTime startTime) { 
        this.startTime = startTime; 
        this.lastUpdateTime = LocalDateTime.now();
    }

    public LocalDateTime getEndTime() { return endTime; }
    public void setEndTime(LocalDateTime endTime) { 
        this.endTime = endTime; 
        this.lastUpdateTime = LocalDateTime.now();
    }

    public int getDurationMinutes() { return durationMinutes; }
    public void setDurationMinutes(int durationMinutes) { 
        this.durationMinutes = durationMinutes; 
        this.lastUpdateTime = LocalDateTime.now();
    }

    public boolean isCompleted() { return completed; }
    public void setCompleted(boolean completed) { 
        this.completed = completed; 
        this.lastUpdateTime = LocalDateTime.now();
        if (completed) {
            calculateAndSetPoints();
        }
    }

    public int getFocusLevel() { return focusLevel; }
    public void setFocusLevel(int focusLevel) { 
        if (focusLevel >= 1 && focusLevel <= 5) {
            this.focusLevel = focusLevel; 
            this.lastUpdateTime = LocalDateTime.now();
        }
    }

    public int getConfidenceLevel() { return confidenceLevel; }
    public void setConfidenceLevel(int confidenceLevel) { 
        if (confidenceLevel >= 1 && confidenceLevel <= 5) {
            this.confidenceLevel = confidenceLevel; 
            this.lastUpdateTime = LocalDateTime.now();
        }
    }

    public String getNotes() { return notes; }
    public void setNotes(String notes) { 
        this.notes = notes; 
        this.lastUpdateTime = LocalDateTime.now();
    }

    public String getSubject() { return subject; }
    public void setSubject(String subject) { 
        this.subject = subject; 
        this.lastUpdateTime = LocalDateTime.now();
    }

    public String getTopic() { return topic; }
    public void setTopic(String topic) { 
        this.topic = topic; 
        this.lastUpdateTime = LocalDateTime.now();
    }

    public String getLocation() { return location; }
    public void setLocation(String location) { 
        this.location = location; 
        this.lastUpdateTime = LocalDateTime.now();
    }

    public String getOutcomeExpected() { return outcomeExpected; }
    public void setOutcomeExpected(String outcomeExpected) { 
        this.outcomeExpected = outcomeExpected; 
        this.lastUpdateTime = LocalDateTime.now();
    }

    public String getActualWork() { return actualWork; }
    public void setActualWork(String actualWork) { 
        this.actualWork = actualWork; 
        this.lastUpdateTime = LocalDateTime.now();
    }

    public String getWhatHelped() { return whatHelped; }
    public void setWhatHelped(String whatHelped) { 
        this.whatHelped = whatHelped; 
        this.lastUpdateTime = LocalDateTime.now();
    }

    public String getWhatDistracted() { return whatDistracted; }
    public void setWhatDistracted(String whatDistracted) { 
        this.whatDistracted = whatDistracted; 
        this.lastUpdateTime = LocalDateTime.now();
    }

    public String getImprovementNote() { return improvementNote; }
    public void setImprovementNote(String improvementNote) { 
        this.improvementNote = improvementNote; 
        this.lastUpdateTime = LocalDateTime.now();
    }

    public int getPointsEarned() { return pointsEarned; }
    public void setPointsEarned(int pointsEarned) { 
        this.pointsEarned = pointsEarned; 
        this.lastUpdateTime = LocalDateTime.now();
    }

    public String getSessionText() { return sessionText; }
    public void setSessionText(String sessionText) { 
        this.sessionText = sessionText; 
        this.lastUpdateTime = LocalDateTime.now();
    }

    public String getGoalId() { return goalId; }
    public void setGoalId(String goalId) { this.goalId = goalId; }

    public String getTaskId() { return taskId; }
    public void setTaskId(String taskId) { this.taskId = taskId; }

    public boolean isActive() { return isActive; }
    public void setActive(boolean isActive) { this.isActive = isActive; }

    public LocalDateTime getLastUpdateTime() { return lastUpdateTime; }
    public void setLastUpdateTime(LocalDateTime lastUpdateTime) { this.lastUpdateTime = lastUpdateTime; }

    public void setCurrentElapsedMinutes(int currentElapsedMinutes) {
        this.currentElapsedMinutes = currentElapsedMinutes;
    }


    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        StudySession that = (StudySession) o;
        return Objects.equals(id, that.id);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id);
    }

    @Override
    public String toString() {
        return "StudySession{" +
                "id='" + id + '\'' +
                ", subject='" + subject + '\'' +
                ", topic='" + topic + '\'' +
                ", duration=" + durationMinutes + "min" +
                ", completed=" + completed +
                ", active=" + isActive +
                ", points=" + pointsEarned +
                '}';
    }
}
