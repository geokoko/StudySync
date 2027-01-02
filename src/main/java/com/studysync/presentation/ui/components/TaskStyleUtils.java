package com.studysync.presentation.ui.components;

import com.studysync.domain.entity.Task;
import com.studysync.domain.entity.StudyGoal;
import com.studysync.domain.entity.StudySession;
import com.studysync.domain.valueobject.TaskStatus;
import javafx.geometry.Insets;
import javafx.scene.control.CheckBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Label;
import javafx.scene.control.Labeled;
import javafx.scene.control.TextArea;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.VBox;

import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * Shared styling helpers for task status rendering and CSS-safe font
 * application, plus shared session-link labels.
 *
 * <p><strong>Why {@code setFont()} is unsafe:</strong> JavaFX re-applies
 * CSS on every scene-graph pulse (tab switch, focus change, window
 * restore, etc.).  If the author stylesheet sets {@code -fx-font-family}
 * on {@code .root}, every {@code .label} inherits that property and the
 * CSS engine constructs a <em>new</em> {@code Font} object — overwriting
 * whatever was set via {@link javafx.scene.text.Font} / {@code setFont()}.
 * Using inline styles ({@code setStyle()}) has higher CSS specificity than
 * any stylesheet rule, so font properties set this way survive
 * re-application.</p>
 */
public final class TaskStyleUtils {

    private TaskStyleUtils() { /* utility class */ }

    public static final String COLOR_PRIMARY = "-app-primary";
    public static final String COLOR_SUCCESS = "-app-success";
    public static final String COLOR_DANGER = "-app-danger";
    public static final String COLOR_PURPLE = "-app-purple";
    public static final String COLOR_ORANGE = "-app-orange";
    public static final String COLOR_WARNING = "-app-warning";
    public static final String COLOR_MUTED = "-app-muted";
    public static final String COLOR_TEXT = "-app-text";

    public static final String TINT_PRIMARY = "-app-tint-primary";
    public static final String TINT_SUCCESS = "-app-tint-success";
    public static final String TINT_DANGER = "-app-tint-danger";
    public static final String TINT_PURPLE = "-app-tint-purple";
    public static final String TINT_ORANGE = "-app-tint-orange";
    public static final String TINT_WARNING = "-app-tint-warning";
    public static final String TINT_NEUTRAL = "-app-tint-neutral";

    // ── CSS-safe font helpers ───────────────────────────────────

    /**
     * Applies bold font of the given size via inline style so it
     * survives CSS re-application.
     */
    public static void fontBold(Labeled node, int size) {
        appendStyle(node, "-fx-font-weight: bold; -fx-font-size: " + size + "px;");
    }

    /** Applies semi-bold font of the given size via inline style. */
    public static void fontSemiBold(Labeled node, int size) {
        appendStyle(node, "-fx-font-weight: 600; -fx-font-size: " + size + "px;");
    }

    /** Applies normal-weight font of the given size via inline style. */
    public static void fontNormal(Labeled node, int size) {
        appendStyle(node, "-fx-font-weight: normal; -fx-font-size: " + size + "px;");
    }

    /** Applies italic font of the given size via inline style. */
    public static void fontItalic(Labeled node, int size) {
        appendStyle(node, "-fx-font-style: italic; -fx-font-size: " + size + "px;");
    }

    /**
     * Applies the Noto Emoji font family at the given size via inline
     * style, so emoji glyphs render correctly and survive CSS
     * re-application.
     */
    public static void fontEmoji(Labeled node, int size) {
        appendStyle(node, "-fx-font-family: 'Noto Emoji'; -fx-font-size: " + size + "px;");
    }

    /**
     * Applies a semantic text colour via inline style. {@code setTextFill}
     * loses to the global {@code .label} rule in styles.css (a scene
     * stylesheet outranks values set from code), so a colour that has to show
     * on a Label in the main or Profile window must be inline.
     * Replaces any previous inline colour; {@code null} restores the stylesheet
     * colour without removing other inline styles.
     */
    public static void textColor(Labeled node, String hex) {
        String existing = node.getStyle();
        String style = existing == null ? ""
                : existing.replaceAll("(?i)(?<![\\w-])-fx-text-fill\\s*:[^;]*(;|$)\\s*", "").trim();
        if (hex != null) {
            style += (style.isEmpty() ? "" : " ") + "-fx-text-fill: " + hex + ";";
        }
        node.setStyle(style);
    }

    /**
     * Creates a small Label with the Noto Emoji font, suitable for use
     * as a {@link Labeled#setGraphic(javafx.scene.Node) graphic} on
     * buttons or labels that mix icon characters with regular text.
     */
    public static Label iconLabel(String icon, int size) {
        Label lbl = new Label(icon);
        fontEmoji(lbl, size);
        return lbl;
    }

    /**
     * Appends CSS properties to a node's existing inline style.
     * If the node already has an inline style, the new properties are
     * appended (separated by a space).
     */
    private static void appendStyle(Labeled node, String css) {
        String existing = node.getStyle();
        if (existing == null || existing.isEmpty()) {
            node.setStyle(css);
        } else {
            node.setStyle(existing + " " + css);
        }
    }

    /**
     * Small muted label naming the goal (or, failing that, the task) a session
     * worked on, or {@code null} when the session is linked to neither.
     */
    public static Label sessionLinkLabel(StudySession session) {
        return sessionLinkLabel(session, null, null);
    }

    /**
     * Overload that resolves linked goals and tasks from caller-owned maps first so
     * rendering session cards does not issue N+1 DB lookups. When {@code goalsById}
     * does not contain a goal (e.g. a goal planned on another date), falls back to
     * {@link StudyGoal#findById(String)}; when {@code tasksById} is supplied it is
     * treated as the full task index.
     */
    public static Label sessionLinkLabel(StudySession session, Map<String, StudyGoal> goalsById,
                                         Map<String, Task> tasksById) {
        String text = null;
        if (session.getGoalId() != null) {
            StudyGoal cachedGoal = goalsById == null ? null : goalsById.get(session.getGoalId());
            if (cachedGoal != null) {
                text = "Goal: " + cachedGoal.getDescription();
            } else {
                text = StudyGoal.findById(session.getGoalId())
                        .map(g -> "Goal: " + g.getDescription()).orElse(null);
            }
        }
        if (text == null && session.getTaskId() != null) {
            if (tasksById != null) {
                Task cachedTask = tasksById.get(session.getTaskId());
                if (cachedTask != null) {
                    text = "Task: " + cachedTask.getTitle();
                }
            } else {
                text = Task.findById(session.getTaskId())
                        .map(t -> "Task: " + t.getTitle()).orElse(null);
            }
        }
        if (text == null) {
            return null;
        }
        boolean truncated = text.codePointCount(0, text.length()) > 40;
        Label link = new Label(truncated ? text.substring(0, text.offsetByCodePoints(0, 37)) + "\u2026" : text);
        link.setGraphic(iconLabel("\u29BF", 10));
        fontNormal(link, 11);
        textColor(link, COLOR_MUTED);
        if (truncated) {
            link.setTooltip(new Tooltip(text));
        }
        return link;
    }

    // ── Border / accent colour keyed by status ──────────────────

    /** Border colour for a task card (delegates to status). */
    public static String taskBorderColor(Task task) {
        return taskBorderColor(task.getStatus());
    }

    /** Border colour keyed directly by status. */
    public static String taskBorderColor(TaskStatus s) {
        return switch (s) {
            case COMPLETED   -> COLOR_SUCCESS;
            case DELAYED     -> COLOR_DANGER;
            case IN_PROGRESS -> COLOR_WARNING;
            case CANCELLED   -> "-app-border";
            case POSTPONED   -> COLOR_PURPLE;
            default          -> COLOR_PRIMARY;
        };
    }

    // ── Card row background (theme-aware tint per status) ───────

    /** Theme-aware background tint for full task-card rows. */
    public static String statusBackground(TaskStatus s) {
        return switch (s) {
            case COMPLETED   -> "-app-status-completed-bg";
            case DELAYED     -> "-app-status-delayed-bg";
            case IN_PROGRESS -> "-app-status-progress-bg";
            case CANCELLED   -> "-app-status-cancelled-bg";
            case POSTPONED   -> "-app-status-postponed-bg";
            default          -> "-app-status-open-bg";
        };
    }

    // ── Status badge background ─────────────────────────────────

    /** Theme-aware background for compact status badges. */
    public static String statusBadgeBg(TaskStatus s) {
        return switch (s) {
            case COMPLETED   -> "-app-status-completed-badge";
            case DELAYED     -> "-app-status-delayed-badge";
            case IN_PROGRESS -> "-app-status-progress-badge";
            case CANCELLED   -> "-app-status-cancelled-badge";
            case POSTPONED   -> "-app-status-postponed-badge";
            default          -> "-app-status-open-badge";
        };
    }

    // ── Badge text colour ───────────────────────────────────────

    /** Text colour for status badges — contrast-checked for light & dark themes. */
    public static String statusTextColor(TaskStatus s) {
        return switch (s) {
            case COMPLETED   -> COLOR_SUCCESS;
            case DELAYED     -> COLOR_DANGER;
            case IN_PROGRESS -> "-app-status-progress-text";
            case CANCELLED   -> "-app-status-cancelled-text";
            case POSTPONED   -> "-app-status-postponed-text";
            default          -> COLOR_PRIMARY;
        };
    }

    // ── Status emoji / icon glyph ───────────────────────────────

    /** Single-character status indicator. */
    public static String statusEmoji(TaskStatus s) {
        return switch (s) {
            case COMPLETED   -> "\u2713"; // ✓
            case DELAYED     -> "\u231B"; // ⏳
            case IN_PROGRESS -> "\u25B6"; // ▶
            case CANCELLED   -> "\u2715"; // ✕
            case POSTPONED   -> "\u23F8"; // ⏸
            default          -> "\u25CB"; // ○
        };
    }

    // ── Overdue / due-today helpers ─────────────────────────────

    /** Red used for overdue task borders and accents. */
    public static final String OVERDUE_COLOR = "-app-overdue";

    /** Amber/orange used for "due today" accents. */
    public static final String DUE_TODAY_COLOR = "-app-due-today";

    /**
     * Returns {@code true} when the task's deadline is strictly before
     * {@code date} and the task is still unresolved.  Recurring tasks count
     * too: their deadline is a real due date now, separate from the
     * end-of-recurrence date.
     */
    public static boolean isOverdue(Task task, LocalDate date) {
        LocalDate deadline = task.getDeadline();
        if (deadline == null) return false;
        TaskStatus s = task.getStatus();
        boolean unresolved = s == TaskStatus.OPEN || s == TaskStatus.IN_PROGRESS
                          || s == TaskStatus.POSTPONED || s == TaskStatus.DELAYED;
        return unresolved && deadline.isBefore(date);
    }

    /**
     * Returns the appropriate border colour for a task on a given date,
     * taking overdue state into account.  When overdue, the border is red
     * regardless of status.
     */
    public static String taskBorderColor(Task task, LocalDate date) {
        if (isOverdue(task, date)) return OVERDUE_COLOR;
        return taskBorderColor(task);
    }

    /** Blue used for reminder accents — informational, not a warning. */
    public static final String REMINDER_COLOR = "-app-reminder";

    /**
     * Creates a small blue badge showing how long is left before the deadline.
     *
     * @param daysLeft days between today and the deadline, never negative
     * @return the badge label
     */
    public static Label createReminderBadge(long daysLeft) {
        Label badge = new Label(daysLeft == 0 ? "Due today" : "In " + daysLeft + (daysLeft == 1 ? " day" : " days"));
        badge.setGraphic(iconLabel("\u23F0", 10));
        badge.setPadding(new Insets(2, 6, 2, 6));
        badge.setStyle("-fx-background-color: " + TINT_PRIMARY + "; -fx-background-radius: 10;");
        fontBold(badge, 10);
        textColor(badge, REMINDER_COLOR);
        return badge;
    }

    // ── Missed recurring-occurrence helpers ─────────────────────

    /** Red used for missed recurring-task occurrence accents. */
    public static final String MISSED_COLOR = "-app-missed";

    public static String attemptTextColor(StudyGoal goal) {
        return switch (goal.getAttemptOutcome()) {
            case ACHIEVED -> COLOR_SUCCESS;
            case MISSED -> COLOR_DANGER;
            case PENDING -> COLOR_PRIMARY;
            case DROPPED -> COLOR_MUTED;
        };
    }

    public static String attemptBackgroundColor(StudyGoal goal) {
        return switch (goal.getAttemptOutcome()) {
            case ACHIEVED -> TINT_SUCCESS;
            case MISSED -> TINT_DANGER;
            case PENDING -> TINT_PRIMARY;
            case DROPPED -> TINT_NEUTRAL;
        };
    }

    public static String retryTextColor() {
        return COLOR_ORANGE;
    }

    public static String retryBackgroundColor() {
        return TINT_ORANGE;
    }

    public static Label createAttemptBadge(String text, String textColor, String backgroundColor) {
        Label badge = new Label(text);
        badge.setPadding(new Insets(2, 7, 2, 7));
        badge.setStyle("-fx-background-color: " + backgroundColor + "; -fx-background-radius: 10;");
        fontBold(badge, 10);
        textColor(badge, textColor);
        return badge;
    }

    /**
     * Creates a small red "Missed" badge for a past calendar date where
     * a recurring task was scheduled but had no achieved linked goal.
     */
    public static Label createMissedBadge() {
        Label badge = new Label("Missed");
        badge.setGraphic(iconLabel("\u26A0", 10));
        badge.setPadding(new Insets(2, 6, 2, 6));
        badge.setStyle("-fx-background-color: " + TINT_DANGER + "; -fx-background-radius: 10;");
        fontBold(badge, 10);
        textColor(badge, MISSED_COLOR);
        return badge;
    }

    /**
     * Creates a "Missed [Day]" badge for carry-forward display on today's
     * planner (e.g. "Missed Mon").
     *
     * @param missedDate the date the occurrence was missed
     */
    public static Label createMissedDayBadge(LocalDate missedDate) {
        String dayName = missedDate.getDayOfWeek()
                .getDisplayName(TextStyle.SHORT, Locale.getDefault());
        Label badge = new Label("Missed " + dayName);
        badge.setGraphic(iconLabel("\u26A0", 10));
        badge.setPadding(new Insets(2, 6, 2, 6));
        badge.setStyle("-fx-background-color: " + TINT_DANGER + "; -fx-background-radius: 10;");
        fontBold(badge, 10);
        textColor(badge, MISSED_COLOR);
        return badge;
    }

    /**
     * A goal's "what done means" checklist, one checkbox per criterion. With a
     * handler each box is live and reports (index, ticked); without one the
     * boxes are disabled. Ignoring the mouse is not enough: assistive technology
     * can still fire an enabled box and flip its displayed tick.
     */
    public static VBox criteriaChecklist(List<StudyGoal.Criterion> criteria, BiConsumer<Integer, Boolean> onToggle) {
        VBox box = new VBox(2);
        for (int i = 0; i < criteria.size(); i++) {
            StudyGoal.Criterion c = criteria.get(i);
            CheckBox check = new CheckBox(c.text());
            check.setSelected(c.done());
            check.setWrapText(true);
            fontNormal(check, 11);
            if (c.done()) {
                textColor(check, COLOR_MUTED);
            }
            if (onToggle != null) {
                int index = i;
                check.setOnAction(e -> onToggle.accept(index, check.isSelected()));
            } else {
                check.setDisable(true);
            }
            box.getChildren().add(check);
        }
        return box;
    }

    /** Suffix such as {@code " \u00B7 2/3"} to append to a goal summary, or {@code ""} when there is no checklist. */
    public static String criteriaProgress(List<StudyGoal.Criterion> criteria) {
        if (criteria.isEmpty()) {
            return "";
        }
        long done = criteria.stream().filter(StudyGoal.Criterion::done).count();
        return " \u00B7 " + done + "/" + criteria.size();
    }

    /**
     * Commits manually typed text from a {@link DatePicker}'s editor into its value without
     * clobbering an initial programmatic value when the control has not yet attached a skin
     * (e.g. off-scene unit tests where the editor text is still blank).
     */
    public static void commitDatePicker(DatePicker picker) {
        if (picker == null) {
            return;
        }
        if (picker.getSkin() != null || !picker.getEditor().getText().isBlank()) {
            picker.commitValue();
        }
    }

    /** Label text for the goal checklist field, shared by every goal form. */
    public static final String CRITERIA_LABEL = "Done when (one criterion per line, optional):";

    /** The goal checklist input, prefilled with one criterion per line. */
    public static TextArea criteriaArea(String initialLines) {
        TextArea area = new TextArea(initialLines == null ? "" : initialLines);
        area.setPromptText("e.g. Solved all exercises / Can explain the theorem without notes");
        area.setPrefRowCount(3);
        area.setWrapText(true);
        return area;
    }
}
