package com.studysync.presentation.ui.components;

import com.studysync.domain.service.DateTimeService;
import com.studysync.domain.service.StudyService;
import com.studysync.domain.service.TaskService;
import com.studysync.domain.service.ScoreBreakdown;
import com.studysync.domain.service.ScoringService;
import com.studysync.domain.entity.StudyGoal;
import com.studysync.domain.entity.StudySession;
import com.studysync.domain.entity.Task;
import com.studysync.domain.entity.DailyReflection;
import com.studysync.domain.entity.OffDay;
import com.studysync.presentation.ui.AppNavigator;
import com.studysync.presentation.ui.ModalManager;
import com.studysync.presentation.ui.ToastHost;
import com.studysync.presentation.ui.UiExecutor;
import com.studysync.presentation.ui.UiPreferences;
import com.studysync.presentation.ui.components.CalendarAgenda.Entry;
import com.studysync.presentation.ui.components.CalendarAgenda.TaskLine;
import com.studysync.presentation.ui.components.CalendarAgenda.Kind;

import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.input.DataFormat;
import javafx.scene.input.Dragboard;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.*;
import javafx.scene.text.Text;
import javafx.event.ActionEvent;
import javafx.scene.Node;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.stream.Collectors;

/**
 * Month or week calendar that names what is planned on each day and, for past
 * days, what actually happened. A side panel shows the selected day, and the
 * active tasks that have no goal planned yet: dragging one onto a day plans
 * it, and dragging a planned goal to another day moves it.
 */
public class CalendarViewPanel extends BorderPane implements RefreshablePanel {
    private static final Logger logger = LoggerFactory.getLogger(CalendarViewPanel.class);

    private enum ViewMode { MONTH, WEEK }

    private record ViewState(ViewMode mode, LocalDate anchor, LocalDate selectedDate) {
        ViewState withSelection(LocalDate date) {
            return new ViewState(mode, anchor, date);
        }
    }

    private final StudyService studyService;
    private final TaskService taskService;
    private final ScoringService scoringService;
    private final DateTimeService dateTimeService;
    private final Executor backgroundExecutor;
    private final ModalManager modalManager;
    private final ToastHost toastHost;
    private final UiPreferences uiPreferences;
    private final AppNavigator appNavigator;

    // UI Components
    private final Label periodLabel = new Label();
    private final ToggleButton monthBtn = new ToggleButton("Month");
    private final ToggleButton weekBtn = new ToggleButton("Week");
    private final Label loadingLabel = new Label("Loading…");
    private final GridPane calendarGrid = new GridPane();
    private final VBox dayPanel = new VBox(16);
    private final VBox toPlanList = new VBox(6);
    private final TabPane sidebar = new TabPane();
    private final Tab dayTab = new Tab("Day");
    private final Tab toPlanTab = new Tab("To plan");
    private SplitPane mainSplitPane;

    // Consecutive clicks page from the latest request. A failed load returns to the visible grid.
    private ViewState displayed;
    private ViewState requested;
    /** Monotonic fence for off-FX-thread range loads; stale results are discarded on arrival. */
    private int loadGeneration;

    // What the visible period was drawn from, kept so selecting a day does
    // not re-query the whole month.
    private final Map<LocalDate, DayData> visibleDays = new LinkedHashMap<>();
    private final Map<LocalDate, List<StudySession>> visibleSessionsByDate = new LinkedHashMap<>();
    private final Map<LocalDate, DailyReflection> visibleReflectionsByDate = new LinkedHashMap<>();
    private final Map<String, Long> visibleGoalSessionCounts = new LinkedHashMap<>();
    private final Map<LocalDate, VBox> cells = new HashMap<>();
    private final Map<String, StudyGoal> movableGoals = new HashMap<>();
    private final Map<String, Task> tasksById = new LinkedHashMap<>();

    // Calendar layout constants
    private static final int MONTH_ENTRY_LIMIT = 4;
    private static final double MONTH_CELL_MIN_HEIGHT = 112;
    private static final double SIDEBAR_WIDTH = 360;

    // Off day (holiday) styling
    private static final String OFF_DAY_COLOR = "-app-off-text";
    private static final String OFF_DAY_ICON = "⚑";

    private static final PseudoClass TODAY = PseudoClass.getPseudoClass("today");
    private static final PseudoClass SELECTED = PseudoClass.getPseudoClass("selected");
    private static final PseudoClass PAST = PseudoClass.getPseudoClass("past");
    private static final PseudoClass OUTSIDE = PseudoClass.getPseudoClass("outside");
    private static final PseudoClass OFF = PseudoClass.getPseudoClass("off");
    private static final PseudoClass DROP = PseudoClass.getPseudoClass("drop");

    private static final DataFormat GOAL_DRAG = dataFormat("application/x-studysync-goal");
    private static final DataFormat TASK_DRAG = dataFormat("application/x-studysync-task");

    private static final DateTimeFormatter DAY_TITLE = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy");

    public CalendarViewPanel(StudyService studyService, TaskService taskService,
                             ScoringService scoringService) {
        this(studyService, taskService, scoringService, new DateTimeService(), UiExecutor.shared(), true);
    }

    public CalendarViewPanel(StudyService studyService, TaskService taskService,
                             ScoringService scoringService, DateTimeService dateTimeService,
                             Executor backgroundExecutor, boolean loadImmediately) {
        this(studyService, taskService, scoringService, dateTimeService, backgroundExecutor,
                null, null, null, loadImmediately);
    }

    public CalendarViewPanel(StudyService studyService, TaskService taskService,
                             ScoringService scoringService, DateTimeService dateTimeService,
                             Executor backgroundExecutor, ModalManager modalManager,
                             ToastHost toastHost, UiPreferences uiPreferences, boolean loadImmediately) {
        this(studyService, taskService, scoringService, dateTimeService, backgroundExecutor,
                modalManager, toastHost, uiPreferences, AppNavigator.noOp(), loadImmediately);
    }

    public CalendarViewPanel(StudyService studyService, TaskService taskService,
                             ScoringService scoringService, DateTimeService dateTimeService,
                             Executor backgroundExecutor, ModalManager modalManager,
                             ToastHost toastHost, UiPreferences uiPreferences,
                             AppNavigator appNavigator, boolean loadImmediately) {
        this.studyService = studyService;
        this.taskService = taskService;
        this.scoringService = scoringService;
        this.dateTimeService = dateTimeService != null ? dateTimeService : new DateTimeService();
        this.backgroundExecutor = backgroundExecutor != null ? backgroundExecutor : UiExecutor.shared();
        this.modalManager = modalManager;
        this.toastHost = toastHost;
        this.uiPreferences = uiPreferences;
        this.appNavigator = appNavigator != null ? appNavigator : AppNavigator.noOp();
        LocalDate today = today();
        displayed = new ViewState(ViewMode.MONTH, today, today);
        requested = displayed;

        getStyleClass().add("panel-bg-alt");

        Node calendarCard = createCalendarCard();
        VBox main = new VBox(12, createToolbar(), calendarCard, createLegend());
        main.setPadding(new Insets(16));
        main.setMinWidth(480);
        VBox.setVgrow(calendarCard, Priority.ALWAYS);

        Node side = createSidebar();
        mainSplitPane = new SplitPane(main, side);
        mainSplitPane.getStyleClass().add("transparent-bg");
        double initialDivider = uiPreferences != null
                ? uiPreferences.getDividerPosition(UiPreferences.DIVIDER_CALENDAR, 0.74) : 0.74;
        mainSplitPane.setDividerPositions(initialDivider);
        // Window resizes go to the calendar; the side panel keeps its width.
        SplitPane.setResizableWithParent(side, false);
        setCenter(mainSplitPane);

        if (loadImmediately) {
            updateDisplay();
        }
    }

    private LocalDate today() {
        return dateTimeService.getCurrentDate();
    }

    private static DataFormat dataFormat(String mimeType) {
        DataFormat existing = DataFormat.lookupMimeType(mimeType);
        return existing != null ? existing : new DataFormat(mimeType);
    }

    // ================================================================
    // LAYOUT
    // ================================================================

    private HBox createToolbar() {
        Button prevBtn = new Button();
        prevBtn.setGraphic(TaskStyleUtils.iconLabel("◀", 12));
        prevBtn.setAccessibleText("Previous period");
        prevBtn.getStyleClass().addAll("btn-primary", "btn-small");
        prevBtn.setTooltip(new Tooltip("Previous"));
        prevBtn.setOnAction(e -> shift(-1));

        Button todayBtn = new Button("Today");
        todayBtn.getStyleClass().addAll("btn-success", "btn-small");
        todayBtn.setOnAction(e -> {
            LocalDate today = today();
            requested = new ViewState(requested.mode(), today, today);
            refresh();
        });

        Button nextBtn = new Button();
        nextBtn.setGraphic(TaskStyleUtils.iconLabel("▶", 12));
        nextBtn.setAccessibleText("Next period");
        nextBtn.getStyleClass().addAll("btn-primary", "btn-small");
        nextBtn.setTooltip(new Tooltip("Next"));
        nextBtn.setOnAction(e -> shift(1));

        TaskStyleUtils.fontBold(periodLabel, 22);
        HBox.setMargin(periodLabel, new Insets(0, 0, 0, 8));

        TaskStyleUtils.fontItalic(loadingLabel, 12);
        TaskStyleUtils.textColor(loadingLabel, TaskStyleUtils.COLOR_MUTED);
        loadingLabel.setVisible(false);
        loadingLabel.setManaged(false);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        ToggleGroup modeGroup = new ToggleGroup();
        monthBtn.setToggleGroup(modeGroup);
        weekBtn.setToggleGroup(modeGroup);
        monthBtn.setSelected(true);
        monthBtn.getStyleClass().addAll("planner-view-toggle", "btn-small");
        weekBtn.getStyleClass().addAll("planner-view-toggle", "btn-small");
        monthBtn.setOnAction(e -> setViewMode(ViewMode.MONTH, monthBtn));
        weekBtn.setOnAction(e -> setViewMode(ViewMode.WEEK, weekBtn));

        HBox toolbar = new HBox(6, prevBtn, todayBtn, nextBtn, periodLabel, loadingLabel, spacer, monthBtn, weekBtn);
        toolbar.setAlignment(Pos.CENTER_LEFT);
        return toolbar;
    }

    private Node createCalendarCard() {
        calendarGrid.setHgap(4);
        calendarGrid.setVgap(4);

        // Fit to the viewport while it is big enough, scroll once the cells hit their minimum.
        ScrollPane scroll = new ScrollPane(calendarGrid);
        scroll.setFitToWidth(true);
        scroll.setFitToHeight(true);
        scroll.getStyleClass().add("transparent-bg");

        VBox card = new VBox(scroll);
        card.getStyleClass().add("section-card-flat");
        VBox.setVgrow(scroll, Priority.ALWAYS);
        return card;
    }

    private Node createLegend() {
        FlowPane legend = new FlowPane(16, 4);
        legend.setAlignment(Pos.CENTER_LEFT);
        legend.getChildren().addAll(
                legendItem(entryIcon(Kind.GOAL_PENDING), TaskStyleUtils.COLOR_PURPLE, "Planned goal"),
                legendItem(entryIcon(Kind.GOAL_ACHIEVED), TaskStyleUtils.COLOR_SUCCESS, "Achieved"),
                legendItem(entryIcon(Kind.GOAL_MISSED), TaskStyleUtils.MISSED_COLOR, "Missed"),
                legendItem(entryIcon(Kind.GOAL_DROPPED), TaskStyleUtils.COLOR_MUTED, "Dropped"),
                legendItem(entryIcon(Kind.DUE), TaskStyleUtils.DUE_TODAY_COLOR, "Deadline"),
                legendItem(entryIcon(Kind.RECURRING), TaskStyleUtils.COLOR_PRIMARY, "Recurring"),
                legendItem(entryIcon(Kind.OVERDUE), TaskStyleUtils.OVERDUE_COLOR, "Overdue (on today)"),
                legendItem(entryIcon(Kind.COMPLETED), TaskStyleUtils.COLOR_SUCCESS, "Task completed"),
                legendItem(OFF_DAY_ICON, OFF_DAY_COLOR, "Off day"),
                legendItem("▬", TaskStyleUtils.COLOR_MUTED,
                        "Study time vs. " + ScoringService.DAILY_MINUTES_TARGET / 60 + "h target"));

        Label dragHint = new Label("Drag a planned goal to move it, or a task from \"To plan\" onto a day to plan it.");
        TaskStyleUtils.fontItalic(dragHint, 11);
        TaskStyleUtils.textColor(dragHint, TaskStyleUtils.COLOR_MUTED);
        legend.getChildren().add(dragHint);
        return legend;
    }

    private HBox legendItem(String icon, String color, String text) {
        Label iconLabel = TaskStyleUtils.iconLabel(icon, 12);
        iconLabel.setMinWidth(Region.USE_PREF_SIZE);
        TaskStyleUtils.textColor(iconLabel, color);
        Label textLabel = new Label(text);
        TaskStyleUtils.fontNormal(textLabel, 11);
        TaskStyleUtils.textColor(textLabel, TaskStyleUtils.COLOR_MUTED);
        HBox item = new HBox(4, iconLabel, textLabel);
        item.setAlignment(Pos.CENTER_LEFT);
        return item;
    }

    private Node createSidebar() {
        dayPanel.setPadding(new Insets(16));
        ScrollPane dayScroll = new ScrollPane(dayPanel);
        dayScroll.setFitToWidth(true);
        dayScroll.getStyleClass().add("transparent-bg");
        dayTab.setContent(dayScroll);

        Label hint = new Label("Active tasks with no goal planned yet. Drag one onto a day to plan it, "
                + "or double-click it to plan it for the selected day.");
        wrap(hint);
        TaskStyleUtils.fontNormal(hint, 11);
        TaskStyleUtils.textColor(hint, TaskStyleUtils.COLOR_MUTED);
        ScrollPane listScroll = new ScrollPane(toPlanList);
        listScroll.setFitToWidth(true);
        listScroll.getStyleClass().add("transparent-bg");
        VBox toPlanBox = new VBox(12, hint, listScroll);
        toPlanBox.setPadding(new Insets(16));
        VBox.setVgrow(listScroll, Priority.ALWAYS);
        toPlanTab.setContent(toPlanBox);

        sidebar.getTabs().addAll(dayTab, toPlanTab);
        sidebar.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        sidebar.getStyleClass().add("cal-sidebar");
        sidebar.setMinWidth(280);
        sidebar.setPrefWidth(SIDEBAR_WIDTH);
        return sidebar;
    }

    private void shift(int periods) {
        LocalDate anchor = requested.anchor();
        LocalDate next = requested.mode() == ViewMode.MONTH ? anchor.plusMonths(periods) : anchor.plusWeeks(periods);
        requested = new ViewState(requested.mode(), next, requested.selectedDate());
        refresh();
    }

    private void setViewMode(ViewMode mode, ToggleButton button) {
        if (!button.isSelected()) {
            button.setSelected(true); // a toggle group would otherwise allow no mode at all
        }
        if (requested.mode() != mode) {
            // Open the week of the selected day rather than wherever the month started.
            requested = new ViewState(mode, requested.selectedDate(), requested.selectedDate());
            refresh();
        }
    }

    // ================================================================
    // RENDERING
    // ================================================================

    private record RangeSnapshot(
            LocalDate from,
            LocalDate to,
            LocalDate today,
            String periodTitle,
            List<Task> tasks,
            Map<LocalDate, DayData> days,
            Map<LocalDate, List<StudySession>> sessionsByDate,
            Map<LocalDate, DailyReflection> reflectionsByDate,
            Map<String, Long> goalSessionCounts,
            Map<String, StudyGoal> movableGoals,
            Set<String> plannedTaskIds) {
    }

    private void refresh() {
        LocalDate today = today();
        LocalDate from;
        LocalDate to;
        String periodTitle;
        LocalDate anchor = requested.anchor();
        if (requested.mode() == ViewMode.MONTH) {
            YearMonth month = YearMonth.from(anchor);
            from = month.atDay(1).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            to = month.atEndOfMonth().with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY));
            periodTitle = month.getMonth().getDisplayName(TextStyle.FULL, Locale.getDefault())
                    + " " + month.getYear();
        } else {
            from = anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            to = from.plusDays(6);
            periodTitle = formatWeek(from, to);
        }

        LocalDate selected = requested.selectedDate();
        int generation = ++loadGeneration;
        setLoading(true);
        CompletableFuture.supplyAsync(() -> fetchRange(from, to, today, selected, periodTitle), backgroundExecutor)
                .whenComplete((snapshot, error) -> Platform.runLater(() -> {
                    if (generation != loadGeneration) {
                        return;
                    }
                    setLoading(false);
                    if (error != null || snapshot == null) {
                        requested = displayed;
                        (displayed.mode() == ViewMode.MONTH ? monthBtn : weekBtn).setSelected(true);
                        Throwable cause = error != null && error.getCause() != null ? error.getCause() : error;
                        logger.warn("Unable to load calendar {}..{}", from, to, error);
                        showError("Could not load calendar", cause != null ? cause.getMessage() : null);
                        return;
                    }
                    displayed = requested;
                    applyRangeSnapshot(snapshot);
                }));
    }

    private void setLoading(boolean loading) {
        loadingLabel.setVisible(loading);
        loadingLabel.setManaged(loading);
    }

    private RangeSnapshot fetchRange(LocalDate from, LocalDate to, LocalDate today,
                                     LocalDate selected, String periodTitle) {
        List<Task> tasks = taskService.getTasks();
        Map<LocalDate, String> offDays = studyService.getOffDays(from, to);
        List<StudyGoal> rangeGoals = studyService.getGoalsInRange(from, to);
        Map<LocalDate, List<Entry>> agenda = CalendarAgenda.build(from, to, today, tasks,
                rangeGoals, taskService::isRecurringOccurrence);

        // Score all past/today days in the visible window in one batched pass; future days stay empty.
        LocalDate scoreTo = to.isAfter(today) ? today : to;
        Map<LocalDate, ScoreBreakdown> scores = from.isAfter(scoreTo)
                ? Map.of()
                : scoringService.scoreByDate(from, scoreTo, rangeGoals);
        Map<LocalDate, List<StudySession>> sessionsByDate = new LinkedHashMap<>();
        if (!from.isAfter(scoreTo)) {
            Map<LocalDate, List<StudySession>> fetchedSessions = studyService.getSessionsInRange(from, scoreTo);
            if (fetchedSessions != null) {
                sessionsByDate.putAll(fetchedSessions);
            }
        }
        Map<LocalDate, DailyReflection> reflectionsByDate = new LinkedHashMap<>();
        if (!from.isAfter(scoreTo)) {
            Map<LocalDate, DailyReflection> fetchedReflections = studyService.getDailyReflectionsInRange(from, scoreTo);
            if (fetchedReflections != null) {
                reflectionsByDate.putAll(fetchedReflections);
            }
        }

        Map<LocalDate, DayData> loadedDays = new LinkedHashMap<>();
        Map<String, StudyGoal> loadedMovable = new HashMap<>();
        Set<String> allGoalIds = rangeGoals.stream()
                .map(StudyGoal::getId)
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
        agenda.forEach((date, entries) -> {
            ScoreBreakdown score = date.isAfter(today)
                    ? ScoreBreakdown.empty(1)
                    : scores.getOrDefault(date, ScoreBreakdown.empty(1));
            loadedDays.put(date, new DayData(date, score, entries, offDays.get(date)));
            entries.stream().filter(Entry::movable).forEach(e -> loadedMovable.put(e.goal().getId(), e.goal()));
        });

        // If the selected day lies outside the visible period (e.g., while paging), prefetch it here
        // off the FX thread so applyRangeSnapshot -> showDay(selectedDate) never blocks on H2.
        if (selected != null && !loadedDays.containsKey(selected)) {
            List<StudyGoal> selectedGoals = studyService.getGoalsForDate(selected);
            selectedGoals.stream()
                    .map(StudyGoal::getId)
                    .filter(id -> id != null && !id.isBlank())
                    .forEach(allGoalIds::add);
            List<Entry> selectedEntries = CalendarAgenda.build(selected, selected, today, tasks,
                    selectedGoals, taskService::isRecurringOccurrence).get(selected);
            ScoreBreakdown selectedScore = selected.isAfter(today)
                    ? ScoreBreakdown.empty(1)
                    : scoringService.scoreByDate(selected, selected, selectedGoals)
                            .getOrDefault(selected, ScoreBreakdown.empty(1));
            loadedDays.put(selected, new DayData(selected, selectedScore, selectedEntries,
                    studyService.getOffDayLabel(selected).orElse(null)));
            if (!selected.isAfter(today)) {
                sessionsByDate.put(selected, studyService.getSessionsForDate(selected));
                reflectionsByDate.put(selected, studyService.getDailyReflectionForDate(selected).orElse(null));
            }
        }

        Map<String, Long> goalSessionCounts = allGoalIds.isEmpty()
                ? Map.of()
                : studyService.getSessionCountsByGoalIds(allGoalIds);
        if (goalSessionCounts == null) {
            goalSessionCounts = Map.of();
        }

        Set<String> plannedTaskIds;
        try {
            plannedTaskIds = studyService.getTaskIdsWithPlannedGoals();
        } catch (Exception e) {
            logger.warn("Unable to load tasks still to plan", e);
            plannedTaskIds = Set.of();
        }
        return new RangeSnapshot(from, to, today, periodTitle, tasks, loadedDays, sessionsByDate,
                reflectionsByDate, goalSessionCounts, loadedMovable, plannedTaskIds);
    }

    private void applyRangeSnapshot(RangeSnapshot snapshot) {
        periodLabel.setText(snapshot.periodTitle());
        visibleDays.clear();
        visibleDays.putAll(snapshot.days());
        visibleSessionsByDate.clear();
        visibleSessionsByDate.putAll(snapshot.sessionsByDate());
        visibleReflectionsByDate.clear();
        visibleReflectionsByDate.putAll(snapshot.reflectionsByDate());
        visibleGoalSessionCounts.clear();
        visibleGoalSessionCounts.putAll(snapshot.goalSessionCounts());
        movableGoals.clear();
        movableGoals.putAll(snapshot.movableGoals());
        tasksById.clear();
        snapshot.tasks().forEach(task -> tasksById.put(task.getId(), task));

        renderGrid(snapshot.from(), snapshot.to(), snapshot.today());
        showDay(displayed.selectedDate());
        renderToPlan(snapshot.today(), snapshot.plannedTaskIds());
    }

    /** A single day outside the visible period, e.g. a selection kept while paging. */
    private DayData loadDay(LocalDate date, LocalDate today) {
        try {
            List<Task> tasks = !tasksById.isEmpty() ? List.copyOf(tasksById.values()) : taskService.getTasks();
            List<StudyGoal> dayGoals = studyService.getGoalsForDate(date);
            List<Entry> entries = CalendarAgenda.build(date, date, today, tasks,
                    dayGoals, taskService::isRecurringOccurrence).get(date);
            ScoreBreakdown score = date.isAfter(today)
                    ? ScoreBreakdown.empty(1)
                    : scoringService.scoreByDate(date, date, dayGoals).getOrDefault(date, ScoreBreakdown.empty(1));
            return new DayData(date, score, entries, studyService.getOffDayLabel(date).orElse(null));
        } catch (Exception e) {
            logger.warn("Unable to load calendar day {}", date, e);
            return DayData.empty(date);
        }
    }

    private void renderGrid(LocalDate from, LocalDate to, LocalDate today) {
        calendarGrid.getChildren().clear();
        calendarGrid.getColumnConstraints().clear();
        calendarGrid.getRowConstraints().clear();
        cells.clear();

        for (int col = 0; col < 7; col++) {
            ColumnConstraints column = new ColumnConstraints();
            column.setPercentWidth(100.0 / 7);
            column.setHgrow(Priority.ALWAYS);
            calendarGrid.getColumnConstraints().add(column);

            Label dayName = new Label(DayOfWeek.of(col + 1).getDisplayName(TextStyle.SHORT, Locale.getDefault()));
            dayName.getStyleClass().add("cal-weekday");
            dayName.setMaxWidth(Double.MAX_VALUE);
            calendarGrid.add(dayName, col, 0);
        }
        calendarGrid.getRowConstraints().add(new RowConstraints());

        long weeks = ChronoUnit.WEEKS.between(from, to.plusDays(1));
        for (int row = 0; row < weeks; row++) {
            RowConstraints constraints = new RowConstraints();
            constraints.setVgrow(Priority.ALWAYS);
            // A week lists every entry, so its row is never shorter than its fullest day
            // (the card scrolls instead); a month shows a few per day and an overflow count.
            constraints.setMinHeight(displayed.mode() == ViewMode.MONTH ? MONTH_CELL_MIN_HEIGHT : Region.USE_PREF_SIZE);
            calendarGrid.getRowConstraints().add(constraints);
        }

        YearMonth month = YearMonth.from(displayed.anchor());
        int index = 0;
        for (LocalDate date = from; !date.isAfter(to); date = date.plusDays(1), index++) {
            DayData day = visibleDays.getOrDefault(date, DayData.empty(date));
            boolean outside = displayed.mode() == ViewMode.MONTH && !YearMonth.from(date).equals(month);
            VBox cell = createDayCell(day, today, outside);
            cells.put(date, cell);
            calendarGrid.add(cell, index % 7, 1 + index / 7);
        }
    }

    private VBox createDayCell(DayData day, LocalDate today, boolean outsideMonth) {
        LocalDate date = day.date();
        boolean week = displayed.mode() == ViewMode.WEEK;

        VBox cell = new VBox(3);
        cell.getStyleClass().add("cal-cell");
        cell.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        cell.pseudoClassStateChanged(TODAY, date.equals(today));
        cell.pseudoClassStateChanged(PAST, date.isBefore(today));
        cell.pseudoClassStateChanged(OUTSIDE, outsideMonth);
        cell.pseudoClassStateChanged(OFF, day.offDayLabel() != null);
        cell.pseudoClassStateChanged(SELECTED, date.equals(displayed.selectedDate()));

        // The weekday row above already names the day, and a narrow week column has no room for it twice.
        Label number = new Label(String.valueOf(date.getDayOfMonth()));
        number.getStyleClass().add("cal-day-number");
        number.setMinWidth(Region.USE_PREF_SIZE);
        Region headerSpacer = new Region();
        HBox.setHgrow(headerSpacer, Priority.ALWAYS);
        HBox header = new HBox(4, number, headerSpacer);
        header.setAlignment(Pos.CENTER_LEFT);
        if (day.score().minutes() > 0) {
            Label minutes = new Label(formatStudyTime(day.score().minutes()));
            minutes.getStyleClass().add("cal-minutes");
            minutes.setMinWidth(Region.USE_PREF_SIZE);
            header.getChildren().add(minutes);
        }
        cell.getChildren().add(header);

        if (day.offDayLabel() != null) {
            Label offDay = new Label(OFF_DAY_ICON + " " + day.offDayLabel());
            offDay.getStyleClass().add("cal-off-label");
            offDay.setMinWidth(0);
            offDay.setTooltip(new Tooltip("Off day - not counted towards global scores"));
            cell.getChildren().add(offDay);
        }

        // One line per task; the day panel lists each goal.
        List<TaskLine> lines = CalendarAgenda.byTask(day.entries());
        int limit = week ? lines.size() : MONTH_ENTRY_LIMIT;
        // "+1 more" would take the same line as the entry it hides.
        if (lines.size() == limit + 1) {
            limit++;
        }
        lines.stream().limit(limit).forEach(line -> cell.getChildren().add(entryRow(line, date, today)));
        if (lines.size() > limit) {
            Label more = new Label("+" + (lines.size() - limit) + " more");
            more.getStyleClass().add("cal-more");
            cell.getChildren().add(more);
        }

        Region filler = new Region();
        VBox.setVgrow(filler, Priority.ALWAYS);
        cell.getChildren().add(filler);
        if (day.score().minutes() > 0) {
            cell.getChildren().add(activityBar(day.score()));
        }

        cell.setOnMouseClicked(e -> {
            if (!e.isStillSincePress()) {
                return;
            }
            select(date);
            if (e.getClickCount() == 2 && !date.isBefore(today)) {
                showAddGoalDialog(date, null);
            }
        });
        installDropTarget(cell, date, today);
        return cell;
    }

    private Node entryRow(TaskLine entry, LocalDate date, LocalDate today) {
        boolean week = displayed.mode() == ViewMode.WEEK;
        Label icon = TaskStyleUtils.iconLabel(entryIcon(entry.kind()), week ? 12 : 10);
        icon.setMinWidth(Region.USE_PREF_SIZE);
        TaskStyleUtils.textColor(icon, entryColor(entry.kind(), date, today));

        Label text = new Label(entry.text());
        TaskStyleUtils.fontNormal(text, week ? 12 : 11);
        switch (entry.kind()) {
            case OVERDUE -> TaskStyleUtils.textColor(text, TaskStyleUtils.OVERDUE_COLOR);
            case GOAL_ACHIEVED, GOAL_MISSED, GOAL_DROPPED, COMPLETED, RECURRING_MISSED ->
                    TaskStyleUtils.textColor(text, TaskStyleUtils.COLOR_MUTED);
            default -> { }
        }
        if (week) {
            // Wrap between words only: a word wider than a narrow column would be split
            // mid-word, so such an entry gets one line with an ellipsis (the tooltip has it all).
            text.setWrapText(true);
            text.widthProperty().addListener((obs, old, width) ->
                    text.setWrapText(wordsFit(text, width.doubleValue())));
        }
        text.setMinWidth(0);
        text.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(text, Priority.ALWAYS);

        HBox row = new HBox(4, icon, text);
        row.setAlignment(week ? Pos.TOP_LEFT : Pos.CENTER_LEFT);
        row.setMinWidth(0);
        row.getStyleClass().add("cal-entry");
        Tooltip.install(row, new Tooltip(entryTooltip(entry, date, today)));
        if (entry.movableGoal() != null && !date.isBefore(today)) {
            PlanningRow.makeDraggable(row, GOAL_DRAG, entry.movableGoal().getId());
        }
        return row;
    }

    private static final Text WORD_PROBE = new Text();

    private static double maxWordWidth(Label label) {
        String text = label.getText();
        if (text == null || text.isEmpty()) {
            return 0;
        }
        WORD_PROBE.setWrappingWidth(0);
        WORD_PROBE.setFont(label.getFont());
        double max = 0;
        for (String word : text.split("\\s+")) {
            WORD_PROBE.setText(word);
            max = Math.max(max, WORD_PROBE.getLayoutBounds().getWidth());
        }
        return max;
    }

    private static boolean wordsFit(Label label, double width) {
        return maxWordWidth(label) <= width;
    }

    private static String entryIcon(Kind kind) {
        return switch (kind) {
            case OVERDUE -> "⚠";
            case DUE -> "⚑";
            case GOAL_PENDING -> "○";
            case RECURRING, RECURRING_MISSED -> "↺";
            case GOAL_MISSED -> "✕";
            case GOAL_DROPPED -> "−";
            case GOAL_ACHIEVED -> "✓";
            case COMPLETED -> "☑";
        };
    }

    private static String entryColor(Kind kind, LocalDate date, LocalDate today) {
        return switch (kind) {
            case OVERDUE -> TaskStyleUtils.OVERDUE_COLOR;
            case DUE -> date.isBefore(today) ? TaskStyleUtils.OVERDUE_COLOR : TaskStyleUtils.DUE_TODAY_COLOR;
            case GOAL_PENDING -> TaskStyleUtils.COLOR_PURPLE;
            case GOAL_DROPPED -> TaskStyleUtils.COLOR_MUTED;
            case RECURRING -> TaskStyleUtils.COLOR_PRIMARY;
            case RECURRING_MISSED, GOAL_MISSED -> TaskStyleUtils.MISSED_COLOR;
            case GOAL_ACHIEVED, COMPLETED -> TaskStyleUtils.COLOR_SUCCESS;
        };
    }

    private static String entryLabel(Entry entry, LocalDate date, LocalDate today) {
        return switch (entry.kind()) {
            case OVERDUE -> "Overdue - was due " + entry.task().getDeadline();
            case DUE -> date.isBefore(today) ? "Deadline (passed)" : "Deadline";
            case GOAL_PENDING -> "Planned goal";
            case RECURRING -> "Recurring - " + entry.task().getRecurringSummary();
            case RECURRING_MISSED -> "Missed recurring occurrence";
            case GOAL_MISSED -> "Missed attempt";
            case GOAL_DROPPED -> "Dropped attempt";
            case GOAL_ACHIEVED -> "Achieved goal";
            case COMPLETED -> "Task completed";
        };
    }

    private static String entryTooltip(TaskLine line, LocalDate date, LocalDate today) {
        StringBuilder text = new StringBuilder(line.title());
        for (Entry entry : line.entries()) {
            text.append("\n").append(entryIcon(entry.kind())).append(' ').append(entryLabel(entry, date, today));
            if (entry.goal() != null) {
                text.append(": ").append(entry.goal().getDescription().replaceAll("\\s+", " "));
            } else if (entry.kind() == Kind.OVERDUE) {
                text.append(" (").append(entry.detail()).append(')');
            }
        }
        if (line.movableGoal() != null && !date.isBefore(today)) {
            text.append("\n\nDrag to another day to move it.");
        }
        return text.toString();
    }

    private Node activityBar(ScoreBreakdown score) {
        double fraction = Math.min(1.0, (double) score.minutes() / ScoringService.DAILY_MINUTES_TARGET);

        Region track = new Region();
        track.getStyleClass().add("cal-bar-track");
        track.setMaxWidth(Double.MAX_VALUE);
        Region fill = new Region();
        fill.setStyle("-fx-background-color: " + productivityHex(score.productivity())
                + "; -fx-background-radius: 3;");

        StackPane bar = new StackPane(track, fill);
        StackPane.setAlignment(fill, Pos.CENTER_LEFT);
        bar.setMinHeight(6);
        bar.setPrefHeight(6);
        bar.setMaxHeight(6);
        fill.maxWidthProperty().bind(bar.widthProperty().multiply(fraction));

        Tooltip.install(bar, new Tooltip(String.format("%s studied (%.0f%% of the %dh target)%n"
                        + "Productivity %.0f%% · %+d pts",
                formatStudyTime(score.minutes()), fraction * 100, ScoringService.DAILY_MINUTES_TARGET / 60,
                score.productivity(), score.points())));
        return bar;
    }

    private static String formatWeek(LocalDate from, LocalDate to) {
        if (from.getMonth() == to.getMonth()) {
            return from.format(DateTimeFormatter.ofPattern("MMMM d")) + " – "
                    + to.format(DateTimeFormatter.ofPattern("d, yyyy"));
        }
        String start = from.getYear() == to.getYear() ? "MMM d" : "MMM d, yyyy";
        return from.format(DateTimeFormatter.ofPattern(start)) + " – "
                + to.format(DateTimeFormatter.ofPattern("MMM d, yyyy"));
    }

    private String formatStudyTime(int minutes) {
        if (minutes >= 60) {
            int hours = minutes / 60;
            int remainingMinutes = minutes % 60;
            if (remainingMinutes == 0) {
                return hours + "h";
            } else {
                return hours + "h" + remainingMinutes + "m";
            }
        } else {
            return minutes + "m";
        }
    }

    // ================================================================
    // SELECTION, DRAG AND DROP
    // ================================================================

    private void select(LocalDate date) {
        VBox previous = cells.get(displayed.selectedDate());
        if (previous != null) {
            previous.pseudoClassStateChanged(SELECTED, false);
        }
        displayed = displayed.withSelection(date);
        requested = requested.withSelection(date);
        VBox cell = cells.get(date);
        if (cell != null) {
            cell.pseudoClassStateChanged(SELECTED, true);
        }
        showDay(date);
        sidebar.getSelectionModel().select(dayTab);
    }

    /** Only today and later accept drops: a goal cannot be planned into the past. */
    private void installDropTarget(VBox cell, LocalDate date, LocalDate today) {
        if (date.isBefore(today)) {
            return;
        }
        cell.setOnDragOver(e -> {
            if (acceptsDrop(e.getDragboard(), date)) {
                e.acceptTransferModes(TransferMode.MOVE);
            }
            e.consume();
        });
        cell.setOnDragEntered(e -> {
            cell.pseudoClassStateChanged(DROP, acceptsDrop(e.getDragboard(), date));
            e.consume();
        });
        cell.setOnDragExited(e -> {
            cell.pseudoClassStateChanged(DROP, false);
            e.consume();
        });
        cell.setOnDragDropped(e -> {
            Dragboard dragboard = e.getDragboard();
            boolean accepted = acceptsDrop(dragboard, date);
            if (accepted && dragboard.hasContent(GOAL_DRAG)) {
                StudyGoal goal = movableGoals.get((String) dragboard.getContent(GOAL_DRAG));
                // Redraw after the gesture: this cell is replaced by the redraw.
                Platform.runLater(() -> moveGoal(goal, date));
            } else if (accepted) {
                Task task = tasksById.get((String) dragboard.getContent(TASK_DRAG));
                // A modal dialog cannot open in the middle of the drag gesture.
                Platform.runLater(() -> showAddGoalDialog(date, task));
            }
            e.setDropCompleted(accepted);
            e.consume();
        });
    }

    private boolean acceptsDrop(Dragboard dragboard, LocalDate date) {
        if (date.isBefore(today())) {
            return false; // the grid was drawn before midnight
        }
        if (dragboard.hasContent(GOAL_DRAG)) {
            StudyGoal goal = movableGoals.get((String) dragboard.getContent(GOAL_DRAG));
            return goal != null && !goal.getDate().equals(date);
        }
        return dragboard.hasContent(TASK_DRAG) && tasksById.containsKey((String) dragboard.getContent(TASK_DRAG));
    }

    private void moveGoal(StudyGoal goal, LocalDate date) {
        try {
            studyService.updateStudyGoalDetails(goal.getId(), goal.getDescription(), date, null);
        } catch (Exception e) {
            logger.warn("Unable to move goal {} to {}", goal.getId(), date, e);
            showError("Could not move goal", e.getMessage());
        }
        refreshAfterMutation();
    }

    // ================================================================
    // TO PLAN
    // ================================================================

    private void renderToPlan(LocalDate today, Set<String> plannedTaskIds) {
        toPlanList.getChildren().clear();
        Set<String> planned = CalendarAgenda.withParents(plannedTaskIds, tasksById.values());
        // Recurring tasks are left out: their schedule already plans them.
        List<Task> unplanned = tasksById.values().stream()
                .filter(task -> CalendarAgenda.isActive(task.getStatus()))
                .filter(task -> !task.isRecurring() && !planned.contains(task.getId()))
                .sorted(Comparator.comparing((Task task) -> task.getDeadline() != null ? task.getDeadline() : LocalDate.MAX)
                        .thenComparing(task -> task.getPriority() != null ? -task.getPriority().stars() : 0)
                        .thenComparing(Task::getTitle, String.CASE_INSENSITIVE_ORDER))
                .toList();

        toPlanTab.setText("To plan (" + unplanned.size() + ")");
        if (unplanned.isEmpty()) {
            Label empty = new Label("Every active task has a goal planned.");
            TaskStyleUtils.fontItalic(empty, 12);
            TaskStyleUtils.textColor(empty, TaskStyleUtils.COLOR_MUTED);
            toPlanList.getChildren().add(empty);
            return;
        }
        unplanned.forEach(task -> toPlanList.getChildren().add(toPlanRow(task, today)));
    }

    private Node toPlanRow(Task task, LocalDate today) {
        LocalDate deadline = task.getDeadline();
        String color = deadline == null ? TaskStyleUtils.COLOR_MUTED
                : deadline.isBefore(today) ? TaskStyleUtils.OVERDUE_COLOR
                : !deadline.isAfter(today.plusDays(2)) ? TaskStyleUtils.DUE_TODAY_COLOR
                : TaskStyleUtils.COLOR_MUTED;
        return PlanningRow.create(taskTitle(task), dueHint(deadline, today), color,
                "Drag onto a day, double-click, or press Enter to plan for the selected day.",
                TASK_DRAG, task.getId(),
                () -> showAddGoalDialog(displayed.selectedDate().isBefore(today) ? today : displayed.selectedDate(), task));
    }

    private static String dueHint(LocalDate deadline, LocalDate today) {
        if (deadline == null) {
            return "no deadline";
        }
        long days = ChronoUnit.DAYS.between(today, deadline);
        if (days < 0) {
            return -days + "d late";
        }
        if (days == 0) {
            return "due today";
        }
        if (days == 1) {
            return "due tomorrow";
        }
        if (days < 7) {
            return "due " + deadline.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.getDefault());
        }
        return "due " + deadline.format(DateTimeFormatter.ofPattern("MMM d"));
    }

    // ================================================================
    // DAY PANEL
    // ================================================================

    /**
     * A day's numbers, straight from {@link ScoringService}, plus the lines
     * the calendar lists for it.
     */
    private record DayData(LocalDate date, ScoreBreakdown score, List<Entry> entries, String offDayLabel) {

        static DayData empty(LocalDate date) {
            return new DayData(date, ScoreBreakdown.empty(1), List.of(), null);
        }

        int totalSessions() {
            return score.sessions();
        }

        int totalMinutes() {
            return score.minutes();
        }

        int avgFocusLevel() {
            return (int) Math.round(score.avgFocus());
        }
    }

    private void showDay(LocalDate date) {
        LocalDate today = today();
        DayData day = visibleDays.containsKey(date) ? visibleDays.get(date) : loadDay(date, today);
        boolean loggable = !date.isAfter(today);
        dayPanel.getChildren().clear();

        Label title = new Label(date.format(DAY_TITLE));
        TaskStyleUtils.fontBold(title, 18);
        wrap(title);
        HBox dayHeader = new HBox(8, title);
        dayHeader.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(title, Priority.ALWAYS);
        if (appNavigator != AppNavigator.noOp()) {
            Hyperlink openPlanner = new Hyperlink("Open in Planner");
            openPlanner.setMinWidth(Region.USE_PREF_SIZE);
            openPlanner.setPadding(Insets.EMPTY);
            TaskStyleUtils.fontSemiBold(openPlanner, 12);
            openPlanner.setOnAction(e -> appNavigator.openPlannerDate(date));
            dayHeader.getChildren().add(openPlanner);
        }
        dayPanel.getChildren().add(dayHeader);

        if (loggable) {
            dayPanel.getChildren().add(createDaySummary(day));
        }

        dayPanel.getChildren().add(createGoalsSection(day, today));

        List<Entry> taskEntries = day.entries().stream().filter(entry -> entry.goal() == null).toList();
        if (!taskEntries.isEmpty()) {
            VBox tasks = new VBox(6, sectionTitle("Tasks", "☑"));
            taskEntries.forEach(entry -> tasks.getChildren().add(createTaskLine(entry, date, today)));
            dayPanel.getChildren().add(tasks);
        }

        if (loggable) {
            Map<String, StudyGoal> dayGoalsById = day.entries().stream()
                    .map(Entry::goal)
                    .filter(goal -> goal != null)
                    .collect(Collectors.toMap(StudyGoal::getId, goal -> goal, (first, second) -> first));
            dayPanel.getChildren().addAll(createSessionsSection(date, dayGoalsById), createReflectionSection(date));
            if (day.score().hasActivity()) {
                TitledPane performance = new TitledPane("Points & insights", createPerformanceSection(day));
                performance.setExpanded(false);
                dayPanel.getChildren().add(performance);
            }
        }

        dayPanel.getChildren().add(createOffDaySection(day));
    }

    /** Wraps a label's text; without the min height a ScrollPane can cut it back to one line. */
    private static void wrap(Label label) {
        label.setWrapText(true);
        label.setMinHeight(Region.USE_PREF_SIZE);
    }

    private Label sectionTitle(String text, String icon) {
        Label title = new Label(text);
        title.setGraphic(TaskStyleUtils.iconLabel(icon, 14));
        TaskStyleUtils.fontBold(title, 14);
        return title;
    }

    private Node createDaySummary(DayData day) {
        ScoreBreakdown score = day.score();
        String text;
        if (!score.hasActivity()) {
            text = "Nothing logged.";
        } else {
            text = formatStudyTime(score.minutes()) + " studied · "
                    + score.sessions() + (score.sessions() == 1 ? " session" : " sessions") + " · "
                    + score.goalsAchieved() + "/" + score.goalsTotal() + " goals · "
                    + score.goalsDropped() + " dropped · "
                    + String.format("%+d pts · %.0f%% productive", score.points(), score.productivity());
        }
        Label summary = new Label(text);
        wrap(summary);
        TaskStyleUtils.fontNormal(summary, 12);
        TaskStyleUtils.textColor(summary, TaskStyleUtils.COLOR_MUTED);
        return summary;
    }

    private Node createGoalsSection(DayData day, LocalDate today) {
        LocalDate date = day.date();
        Label title = sectionTitle("Goals", "◎");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox header = new HBox(8, title, spacer);
        header.setAlignment(Pos.CENTER_LEFT);
        if (!date.isBefore(today)) {
            Button addGoalBtn = new Button("+ Add Goal");
            addGoalBtn.getStyleClass().addAll("btn-purple", "btn-small");
            addGoalBtn.setOnAction(e -> showAddGoalDialog(date, null));
            header.getChildren().add(addGoalBtn);
        }

        VBox section = new VBox(8, header);
        List<StudyGoal> goals = day.entries().stream().map(Entry::goal).filter(goal -> goal != null).toList();
        if (goals.isEmpty()) {
            Label none = new Label(date.isBefore(today) ? "No goals were planned."
                    : "No goals planned yet. Drag a task here from \"To plan\", or add one.");
            wrap(none);
            TaskStyleUtils.fontItalic(none, 12);
            TaskStyleUtils.textColor(none, TaskStyleUtils.COLOR_MUTED);
            section.getChildren().add(none);
        } else {
            Set<String> goalIds = goals.stream().map(StudyGoal::getId).collect(Collectors.toSet());
            Map<String, Long> sessionCounts = visibleGoalSessionCounts.keySet().containsAll(goalIds)
                    ? visibleGoalSessionCounts
                    : StudySession.countByGoalIds(goalIds);
            goals.forEach(goal -> section.getChildren().add(
                    createStudyGoalBox(goal, sessionCounts.getOrDefault(goal.getId(), 0L))));
        }
        return section;
    }

    private Node createTaskLine(Entry entry, LocalDate date, LocalDate today) {
        Label icon = TaskStyleUtils.iconLabel(entryIcon(entry.kind()), 12);
        TaskStyleUtils.textColor(icon, entryColor(entry.kind(), date, today));
        Label name = new Label(entry.title());
        TaskStyleUtils.fontSemiBold(name, 12);
        Label kind = new Label(entry.kind() == Kind.OVERDUE ? entry.detail() : entryLabel(entry, date, today));
        TaskStyleUtils.fontNormal(kind, 11);
        TaskStyleUtils.textColor(kind, entryColor(entry.kind(), date, today));

        DayTaskLine line = new DayTaskLine(icon, name, kind);
        String tooltip = entry.title();
        if (entry.task() != null && entry.task().getCategory() != null && !entry.task().getCategory().isBlank()) {
            tooltip += "\nCategory: " + entry.task().getCategory();
        }
        if (entry.task() != null && appNavigator != AppNavigator.noOp()) {
            tooltip += "\nClick or press Enter to open in Tasks";
            line.setCursor(javafx.scene.Cursor.HAND);
            line.setFocusTraversable(true);
            line.setAccessibleRole(javafx.scene.AccessibleRole.HYPERLINK);
            line.setAccessibleText("Open task " + entry.title());
            line.setOnMouseClicked(e -> {
                if (e.getButton() == javafx.scene.input.MouseButton.PRIMARY) {
                    appNavigator.openTask(entry.task().getId());
                }
            });
            line.setOnKeyPressed(e -> {
                if (e.getCode() == javafx.scene.input.KeyCode.ENTER
                        || e.getCode() == javafx.scene.input.KeyCode.SPACE) {
                    appNavigator.openTask(entry.task().getId());
                    e.consume();
                }
            });
        }
        // Also the full title when one word is too wide for the panel and the name is cut short.
        Tooltip.install(line, new Tooltip(tooltip));
        return line;
    }

    /**
     * A day-panel task line: icon, name, then its status. The status sits at the right while every
     * word of the name still fits beside it; otherwise it goes under the name and wraps there, so a
     * long status (a recurring schedule) cannot squeeze the name down to a letter per line. The name
     * wraps between words, or is cut short with an ellipsis when one word is wider than its column.
     *
     * <p>The placement is computed from snapped widths in both height calculation and layout without
     * mutating {@code wrapText} during measurement, so they always agree and never overflow by 1px.</p>
     */
    static final class DayTaskLine extends Region {
        private static final double GAP = 6;
        private static final double ROW_GAP = 2;
        private final Label icon;
        private final Label name;
        private final Label status;
        private String cachedNameText;
        private javafx.scene.text.Font cachedNameFont;
        private double cachedMaxWordWidth = -1;

        DayTaskLine(Label icon, Label name, Label status) {
            this.icon = icon;
            this.name = name;
            this.status = status;
            name.setWrapText(true);
            status.setWrapText(true);
            getChildren().addAll(icon, name, status);
            getStyleClass().add("cal-task-line");
        }

        private double maxWordWidth() {
            String text = name.getText();
            javafx.scene.text.Font font = name.getFont();
            if (cachedMaxWordWidth < 0 || !java.util.Objects.equals(text, cachedNameText)
                    || !java.util.Objects.equals(font, cachedNameFont)) {
                cachedNameText = text;
                cachedNameFont = font;
                cachedMaxWordWidth = CalendarViewPanel.maxWordWidth(name);
            }
            return cachedMaxWordWidth;
        }

        /** Whether the status goes beside the name at this width of the whole line. */
        boolean statusBesideAt(double width) {
            return maxWordWidth() <= nameWidth(width, true);
        }

        private double snappedIconWidth() {
            return snapSizeX(icon.prefWidth(-1));
        }

        private double snappedStatusWidth() {
            return snapSizeX(status.prefWidth(-1));
        }

        private double nameX() {
            return snapPositionX(snappedLeftInset() + snappedIconWidth() + GAP);
        }

        private double nameWidth(double width, boolean beside) {
            double right = snapPositionX(width - snappedRightInset());
            double stacked = Math.max(0, right - nameX());
            return beside ? Math.max(0, stacked - GAP - snappedStatusWidth()) : stacked;
        }

        /** Measures name height without mutating {@code wrapText} during computePrefHeight. */
        private double measureNameHeight(double width, boolean shouldWrap) {
            if (!shouldWrap) {
                return name.prefHeight(-1);
            }
            if (name.isWrapText()) {
                return name.prefHeight(width);
            }
            WORD_PROBE.setFont(name.getFont());
            WORD_PROBE.setText(name.getText() == null ? "" : name.getText());
            WORD_PROBE.setWrappingWidth(width);
            double wrapped = WORD_PROBE.getLayoutBounds().getHeight()
                    + name.snappedTopInset() + name.snappedBottomInset();
            WORD_PROBE.setWrappingWidth(0);
            return Math.max(name.prefHeight(-1), snapSizeY(wrapped));
        }

        /** Its height depends on its width, so parents must ask for it with the width they give. */
        @Override
        public Orientation getContentBias() {
            return Orientation.HORIZONTAL;
        }

        @Override
        protected double computeMinWidth(double height) {
            // As narrow as the panel needs: the status moves under the name and the name wraps.
            return snappedLeftInset() + snappedRightInset() + snappedIconWidth() + GAP;
        }

        @Override
        protected double computePrefWidth(double height) {
            return snappedLeftInset() + snappedRightInset() + snappedIconWidth() + GAP
                    + snapSizeX(name.prefWidth(-1)) + GAP + snappedStatusWidth();
        }

        @Override
        protected double computeMinHeight(double width) {
            return computePrefHeight(width);
        }

        @Override
        protected double computePrefHeight(double width) {
            double lineWidth = width < 0 ? computePrefWidth(-1) : width;
            boolean beside = statusBesideAt(lineWidth);
            double availableNameWidth = nameWidth(lineWidth, beside);
            boolean shouldWrap = maxWordWidth() <= availableNameWidth;
            double nameHeight = measureNameHeight(availableNameWidth, shouldWrap);
            double height = beside
                    ? Math.max(icon.prefHeight(-1), Math.max(nameHeight, status.prefHeight(-1)))
                    : Math.max(icon.prefHeight(-1), nameHeight + ROW_GAP + status.prefHeight(availableNameWidth));
            return snappedTopInset() + snappedBottomInset() + height;
        }

        @Override
        protected void layoutChildren() {
            double left = snappedLeftInset();
            double top = snappedTopInset();
            double right = snapPositionX(getWidth() - snappedRightInset());
            boolean beside = statusBesideAt(getWidth());
            double iconWidth = snappedIconWidth();
            double iconHeight = icon.prefHeight(-1);
            double x = nameX();
            double availableNameWidth = nameWidth(getWidth(), beside);
            boolean shouldWrap = maxWordWidth() <= availableNameWidth;
            if (name.isWrapText() != shouldWrap) {
                name.setWrapText(shouldWrap);
            }
            double nameHeight = measureNameHeight(availableNameWidth, shouldWrap);
            if (beside) {
                double statusWidth = snappedStatusWidth();
                double statusHeight = status.prefHeight(-1);
                double height = Math.max(iconHeight, Math.max(nameHeight, statusHeight));
                place(icon, left, top + (height - iconHeight) / 2, iconWidth, iconHeight);
                place(name, x, top + (height - nameHeight) / 2, availableNameWidth, nameHeight);
                place(status, right - statusWidth, top + (height - statusHeight) / 2, statusWidth, statusHeight);
            } else {
                double stackedWidth = Math.max(0, right - x);
                place(icon, left, top, iconWidth, iconHeight);
                place(name, x, top, stackedWidth, nameHeight);
                place(status, x, top + nameHeight + ROW_GAP, stackedWidth, status.prefHeight(stackedWidth));
            }
        }

        private void place(Label label, double x, double y, double width, double height) {
            label.resizeRelocate(snapPositionX(x), snapPositionY(y),
                    Math.max(0, snapSizeX(width)), Math.max(0, snapSizeY(height)));
        }
    }

    private Node createSessionsSection(LocalDate date, Map<String, StudyGoal> dayGoalsById) {
        VBox section = new VBox(8, sectionTitle("Sessions", "▸"));
        List<StudySession> studySessions = visibleSessionsByDate.containsKey(date)
                ? visibleSessionsByDate.get(date)
                : studyService.getSessionsForDate(date);
        if (studySessions == null || studySessions.isEmpty()) {
            Label none = new Label("No sessions recorded.");
            TaskStyleUtils.fontItalic(none, 12);
            TaskStyleUtils.textColor(none, TaskStyleUtils.COLOR_MUTED);
            section.getChildren().add(none);
            return section;
        }
        studySessions.forEach(session -> section.getChildren().add(createStudySessionBox(session, dayGoalsById)));
        return section;
    }

    /**
     * Off-day control for a single day. Marking a day off keeps everything
     * logged on it visible here, but takes it out of the global scores shown
     * in the profile panel.
     */
    private VBox createOffDaySection(DayData day) {
        LocalDate date = day.date();
        VBox section = new VBox(10);
        section.getStyleClass().add("cal-off-card");

        String offDayLabel = day.offDayLabel();
        boolean isOffDay = offDayLabel != null;

        Label title = new Label(isOffDay ? "Off day: " + offDayLabel : "Off day / holiday");
        title.setGraphic(TaskStyleUtils.iconLabel(OFF_DAY_ICON, 14));
        wrap(title);
        TaskStyleUtils.fontBold(title, 14);
        TaskStyleUtils.textColor(title, OFF_DAY_COLOR);

        Label hint = new Label(isOffDay
                ? "Nothing on this day counts towards your global scores, and it never breaks your study streak."
                : "Mark this day off (holiday, sick day, break) to keep it out of your global scores.");
        TaskStyleUtils.fontNormal(hint, 12);
        wrap(hint);

        Button toggleBtn = new Button(isOffDay ? "Remove off-day" : "Mark as off-day");
        toggleBtn.setGraphic(TaskStyleUtils.iconLabel(isOffDay ? "✕" : OFF_DAY_ICON, 12));
        toggleBtn.getStyleClass().addAll(isOffDay ? "btn-gray" : "btn-warning", "btn-small");
        toggleBtn.setOnAction(e -> {
            if (isOffDay) {
                studyService.clearOffDay(date);
                notifySuccess("Off day removed.");
                refreshAfterMutation();
            } else if (modalManager != null) {
                showMarkOffDayModal(date);
            } else {
                TextInputDialog prompt = new TextInputDialog(OffDay.DEFAULT_LABEL);
                prompt.initOwner(section.getScene() != null ? section.getScene().getWindow() : null);
                prompt.setTitle("Mark Off Day");
                prompt.setHeaderText("Mark " + date.format(DAY_TITLE) + " as an off day");
                prompt.setContentText("Label:");

                String chosenLabel = prompt.showAndWait().orElse(null);
                if (chosenLabel == null) {
                    return;
                }
                studyService.markOffDay(date, chosenLabel);
                refreshAfterMutation();
            }
        });

        section.getChildren().addAll(title, hint, toggleBtn);
        return section;
    }

    private VBox createReflectionSection(LocalDate date) {
        VBox section = new VBox(10);
        section.getStyleClass().add("cal-reflection-card");

        Label reflectionTitle = new Label("Daily Reflection");
        reflectionTitle.setGraphic(TaskStyleUtils.iconLabel("✎", 14));
        TaskStyleUtils.fontBold(reflectionTitle, 14);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox reflectionHeader = new HBox(8, reflectionTitle, spacer);
        reflectionHeader.setAlignment(Pos.CENTER_LEFT);
        if (appNavigator != AppNavigator.noOp()) {
            Hyperlink openDiary = new Hyperlink("Open in Diary");
            openDiary.setPadding(Insets.EMPTY);
            TaskStyleUtils.fontSemiBold(openDiary, 12);
            openDiary.setOnAction(e -> appNavigator.openDiaryDate(date));
            reflectionHeader.getChildren().add(openDiary);
        }

        try {
            DailyReflection reflection = visibleReflectionsByDate.containsKey(date)
                    ? visibleReflectionsByDate.get(date)
                    : studyService.getDailyReflectionForDate(date).orElse(null);
            if (reflection != null && reflection.getReflectionText() != null && !reflection.getReflectionText().trim().isEmpty()) {
                TextArea reflectionArea = new TextArea(reflection.getReflectionText());
                reflectionArea.setEditable(false);
                reflectionArea.setPrefRowCount(4);
                reflectionArea.setWrapText(true);
                section.getChildren().addAll(reflectionHeader, reflectionArea);
            } else {
                Label noReflectionLabel = new Label("No reflection recorded for this day.");
                TaskStyleUtils.fontItalic(noReflectionLabel, 12);
                TaskStyleUtils.textColor(noReflectionLabel, TaskStyleUtils.COLOR_MUTED);
                section.getChildren().addAll(reflectionHeader, noReflectionLabel);
            }
        } catch (Exception e) {
            Label errorLabel = new Label("Unable to load reflection data.");
            TaskStyleUtils.textColor(errorLabel, TaskStyleUtils.COLOR_DANGER);
            section.getChildren().addAll(reflectionHeader, errorLabel);
        }

        return section;
    }

    private VBox createPerformanceSection(DayData dayData) {
        VBox content = new VBox(14);

        // Performance breakdown
        VBox metricsBreakdown = new VBox(10);

        // Where the day's points came from — worth spelling out now that
        // finishing a task late can subtract from the total.
        ScoreBreakdown score = dayData.score();
        if (score.points() != 0 || score.taskPoints() != 0) {
            GridPane pointsGrid = new GridPane();
            pointsGrid.setHgap(20);
            pointsGrid.setVgap(8);

            pointsGrid.add(new Label("Sessions:"), 0, 0);
            pointsGrid.add(new Label(String.format("%+d pts", score.sessionPoints())), 1, 0);

            pointsGrid.add(new Label("Goals achieved:"), 0, 1);
            pointsGrid.add(new Label(String.format("%+d pts", score.goalPoints())), 1, 1);

            pointsGrid.add(new Label("Tasks completed:"), 0, 2);
            Label taskPointsLabel = new Label(String.format("%+d pts", score.taskPoints()));
            TaskStyleUtils.textColor(taskPointsLabel,
                    score.taskPoints() < 0 ? TaskStyleUtils.OVERDUE_COLOR : TaskStyleUtils.COLOR_SUCCESS);
            pointsGrid.add(taskPointsLabel, 1, 2);

            Label totalLabel = new Label("Day total:");
            TaskStyleUtils.fontBold(totalLabel, 12);
            Label totalValue = new Label(score.points() + " pts");
            TaskStyleUtils.fontBold(totalValue, 12);
            pointsGrid.add(totalLabel, 0, 3);
            pointsGrid.add(totalValue, 1, 3);

            metricsBreakdown.getChildren().add(pointsGrid);

            if (score.taskPoints() < 0) {
                Label hint = new Label("Negative task points mean a task was finished after its deadline, "
                        + "or its deadline was pushed back.");
                TaskStyleUtils.fontItalic(hint, 11);
                TaskStyleUtils.textColor(hint, TaskStyleUtils.COLOR_MUTED);
                wrap(hint);
                metricsBreakdown.getChildren().add(hint);
            }
        }

        // Efficiency metrics
        if (dayData.totalSessions() > 0) {
            double pointsPerMinute = dayData.totalMinutes() > 0 ? (double) dayData.score().points() / dayData.totalMinutes() : 0;
            double pointsPerSession = (double) dayData.score().points() / dayData.totalSessions();
            double avgSessionLength = (double) dayData.totalMinutes() / dayData.totalSessions();

            GridPane efficiencyGrid = new GridPane();
            efficiencyGrid.setHgap(20);
            efficiencyGrid.setVgap(8);

            efficiencyGrid.add(new Label("Points per Minute:"), 0, 0);
            efficiencyGrid.add(new Label(String.format("%.2f", pointsPerMinute)), 1, 0);

            efficiencyGrid.add(new Label("Points per Session:"), 0, 1);
            efficiencyGrid.add(new Label(String.format("%.1f", pointsPerSession)), 1, 1);

            efficiencyGrid.add(new Label("Avg Session Length:"), 0, 2);
            efficiencyGrid.add(new Label(String.format("%.0f min", avgSessionLength)), 1, 2);

            efficiencyGrid.add(new Label("Average Focus:"), 0, 3);
            efficiencyGrid.add(new Label(dayData.avgFocusLevel() + "/5"), 1, 3);

            metricsBreakdown.getChildren().add(efficiencyGrid);
        }

        content.getChildren().addAll(metricsBreakdown, createRecommendationsSection(dayData));
        return content;
    }

    private VBox createRecommendationsSection(DayData dayData) {
        VBox section = new VBox(10);
        section.getStyleClass().add("cal-insights-card");

        Label recommendationsTitle = new Label("•  Insights & Recommendations");
        TaskStyleUtils.fontBold(recommendationsTitle, 14);

        VBox recommendations = new VBox(5);

        // Generate recommendations based on performance
        if (dayData.totalSessions() == 0) {
            recommendations.getChildren().add(createRecommendationLabel("• No study activity recorded - consider setting daily study goals"));
        } else {
            if (dayData.avgFocusLevel() < 3) {
                recommendations.getChildren().add(createRecommendationLabel("• Focus level could be improved - try removing distractions"));
            }

            if (dayData.totalMinutes() < 60) {
                recommendations.getChildren().add(createRecommendationLabel("• Consider longer study sessions for better deep work"));
            }

            if (dayData.score().goalsTotal() > 0 && dayData.score().goalsAchieved() < dayData.score().goalsTotal()) {
                recommendations.getChildren().add(createRecommendationLabel("• Some goals were missed - review and adjust goal difficulty"));
            }

            if (dayData.score().productivity() >= 80) {
                recommendations.getChildren().add(createRecommendationLabel("• Excellent productivity day! Keep up the great work!"));
            }
        }

        section.getChildren().addAll(recommendationsTitle, recommendations);
        return section;
    }

    private Label createRecommendationLabel(String text) {
        Label label = new Label(text);
        TaskStyleUtils.fontNormal(label, 12);
        wrap(label);
        return label;
    }

    private static String productivityHex(double score) {
        if (score >= 80) return TaskStyleUtils.COLOR_SUCCESS;
        else if (score >= 60) return TaskStyleUtils.COLOR_PRIMARY;
        else if (score >= 40) return TaskStyleUtils.COLOR_WARNING;
        else return TaskStyleUtils.COLOR_DANGER;
    }

    private VBox createStudyGoalBox(StudyGoal goal, long linkedSessionCount) {
        VBox goalBox = new VBox(8);
        goalBox.setPadding(new Insets(12));

        String backgroundColor;
        String borderColor;

        if (goal.isDroppedAttempt()) {
            backgroundColor = TaskStyleUtils.TINT_NEUTRAL;
            borderColor = TaskStyleUtils.COLOR_MUTED;
        } else if (goal.isFailed()) {
            backgroundColor = TaskStyleUtils.TINT_DANGER;
            borderColor = TaskStyleUtils.OVERDUE_COLOR;
        } else if (goal.isAchieved()) {
            backgroundColor = TaskStyleUtils.TINT_SUCCESS;
            borderColor = TaskStyleUtils.COLOR_SUCCESS;
        } else if (goal.isDelayed()) {
            double intensity = goal.getDelayColorIntensity();
            if (intensity <= 0.3) {
                backgroundColor = TaskStyleUtils.TINT_ORANGE;
                borderColor = TaskStyleUtils.COLOR_ORANGE;
            } else {
                backgroundColor = TaskStyleUtils.TINT_DANGER;
                borderColor = TaskStyleUtils.COLOR_DANGER;
            }
        } else {
            backgroundColor = TaskStyleUtils.TINT_PURPLE;
            borderColor = TaskStyleUtils.COLOR_PURPLE;
        }

        goalBox.setStyle("-fx-background-color: " + backgroundColor + "; -fx-background-radius: 8; -fx-border-color: " + borderColor + "; -fx-border-radius: 8;");

        // Status and description
        String statusIcon;
        String statusText;
        if (goal.isDroppedAttempt()) {
            statusIcon = "−";
            statusText = "Dropped attempt";
        } else if (goal.isFailed()) {
            statusIcon = "✕";
            statusText = "Missed attempt";
        } else if (goal.isAchieved()) {
            statusIcon = "✅";
            statusText = "Achieved Goal";
        } else if (goal.isDelayed()) {
            statusIcon = "[!] ";
            statusText = "Retry Goal";
        } else {
            statusIcon = "○";
            statusText = "Pending Goal";
        }

        Label statusLabel = new Label(statusIcon + " " + statusText);
        TaskStyleUtils.fontBold(statusLabel, 12);
        if (goal.isFailed()) {
            TaskStyleUtils.textColor(statusLabel, TaskStyleUtils.OVERDUE_COLOR);
        }

        LocalDate currentToday = today();
        boolean interactive = !goal.isFailed() && !goal.isDroppedAttempt()
                && !goal.isAchievedBefore(currentToday)
                && currentToday.equals(goal.getDate());

        Label descriptionLabel = new Label("◎ " + goal.getDescription());
        TaskStyleUtils.fontNormal(descriptionLabel, 13);
        wrap(descriptionLabel);

        Task linkedTask = goal.getTaskId() != null ? tasksById.get(goal.getTaskId()) : null;

        Label attemptLabel = new Label(formatGoalAttemptSummary(goal, linkedSessionCount));
        wrap(attemptLabel);
        TaskStyleUtils.fontNormal(attemptLabel, 11);
        TaskStyleUtils.textColor(attemptLabel,
                goal.getMissedAttemptCount() > 0 ? TaskStyleUtils.COLOR_ORANGE : TaskStyleUtils.COLOR_MUTED);

        if (interactive) {
            CheckBox achievedBox = new CheckBox();
            achievedBox.setSelected(goal.isAchieved());
            achievedBox.setAccessibleText("Achieve goal: " + goal.getDescription());
            achievedBox.setOnAction(e -> {
                try {
                    studyService.updateStudyGoalAchievement(goal.getId(), achievedBox.isSelected(), null);
                    refreshAfterMutation();
                } catch (Exception ex) {
                    showError("Could not update goal", ex.getMessage());
                    refresh();
                }
            });
            HBox titleRow = new HBox(8, achievedBox, descriptionLabel);
            titleRow.setAlignment(Pos.TOP_LEFT);
            HBox.setHgrow(descriptionLabel, Priority.ALWAYS);
            goalBox.getChildren().addAll(statusLabel, titleRow);
        } else {
            goalBox.getChildren().addAll(statusLabel, descriptionLabel);
        }
        if (linkedTask != null) {
            if (appNavigator != AppNavigator.noOp()) {
                Hyperlink taskLink = new Hyperlink("Task: " + taskTitle(linkedTask));
                taskLink.setWrapText(true);
                taskLink.setPadding(Insets.EMPTY);
                TaskStyleUtils.fontSemiBold(taskLink, 11);
                taskLink.setOnAction(e -> appNavigator.openTask(linkedTask.getId()));
                goalBox.getChildren().add(taskLink);
            } else {
                Label taskLabel = new Label("Task: " + taskTitle(linkedTask));
                wrap(taskLabel);
                TaskStyleUtils.fontSemiBold(taskLabel, 11);
                TaskStyleUtils.textColor(taskLabel, TaskStyleUtils.COLOR_PURPLE);
                goalBox.getChildren().add(taskLabel);
            }
        }
        if (!goal.getCriteria().isEmpty()) {
            goalBox.getChildren().add(TaskStyleUtils.criteriaChecklist(goal.getCriteria(),
                    interactive ? (index, done) -> {
                        try {
                            studyService.setGoalCriterionDone(goal.getId(), index, done);
                            refreshAfterMutation();
                        } catch (Exception ex) {
                            showError("Could not update checklist item", ex.getMessage());
                            refresh();
                        }
                    } : null));
        }
        goalBox.getChildren().add(attemptLabel);
        if (goal.isDropped() && goal.getDropReason() != null) {
            Label reason = new Label("Reason: " + goal.getDropReason());
            wrap(reason);
            goalBox.getChildren().add(reason);
        }

        // Action buttons
        FlowPane actionBox = new FlowPane(8, 6);
        actionBox.setAlignment(Pos.CENTER_RIGHT);

        Button editBtn = new Button("Edit");
        editBtn.getStyleClass().addAll("btn-primary", "btn-small");
        editBtn.setOnAction(e -> showEditGoalDialog(goal));
        actionBox.getChildren().add(editBtn);

        actionBox.getChildren().add(GoalActions.menu(goal, studyService, currentToday, this::refreshAfterMutation, modalManager));

        // Delete button — permanent removal
        Button deleteBtn = new Button("Delete");
        deleteBtn.setGraphic(TaskStyleUtils.iconLabel("✕", 12));
        deleteBtn.getStyleClass().addAll("btn-danger", "btn-small");
        deleteBtn.setOnAction(e -> {
            if (modalManager != null) {
                modalManager.confirm(
                        "Delete Study Goal",
                        "Permanently delete this study goal? This cannot be undone.\nGoal: " + goal.getDescription(),
                        "Delete",
                        "btn-danger",
                        () -> {
                            studyService.deleteStudyGoal(goal.getId());
                            notifySuccess("Goal deleted.");
                            refreshAfterMutation();
                        });
                return;
            }
            Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION);
            confirmation.initOwner(goalBox.getScene() != null ? goalBox.getScene().getWindow() : null);
            confirmation.setTitle("Delete Study Goal");
            confirmation.setHeaderText("Permanently delete this study goal?");
            confirmation.setContentText("This cannot be undone.\nGoal: " + goal.getDescription());

            confirmation.showAndWait().ifPresent(response -> {
                if (response == ButtonType.OK) {
                    studyService.deleteStudyGoal(goal.getId());
                    refreshAfterMutation();
                }
            });
        });

        actionBox.getChildren().add(deleteBtn);
        goalBox.getChildren().add(actionBox);

        return goalBox;
    }

    private void showMarkOffDayModal(LocalDate date) {
        VBox card = new VBox(12);
        card.setPadding(new Insets(22));
        card.getStyleClass().add("modal-card");
        card.setMaxWidth(420);
        card.setMaxHeight(Region.USE_PREF_SIZE);

        Label title = new Label("Mark Off Day");
        TaskStyleUtils.fontBold(title, 17);
        Label subtitle = new Label("Mark " + date.format(DAY_TITLE) + " as an off day");
        wrap(subtitle);

        TextField labelField = new TextField(OffDay.DEFAULT_LABEL);
        labelField.setAccessibleText("Off day label");

        Button cancelBtn = new Button("Cancel");
        cancelBtn.getStyleClass().addAll("btn-cancel", "btn-modal");
        cancelBtn.setOnAction(e -> modalManager.closeTop());

        Button saveBtn = new Button("Mark Off Day");
        saveBtn.getStyleClass().addAll("btn-warning", "btn-modal");
        saveBtn.setDefaultButton(true);
        saveBtn.setOnAction(e -> {
            studyService.markOffDay(date, labelField.getText());
            modalManager.closeTop();
            notifySuccess("Marked as off day.");
            refreshAfterMutation();
        });

        HBox buttons = new HBox(10, cancelBtn, saveBtn);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        card.getChildren().addAll(title, subtitle, new Label("Label:"), labelField, buttons);
        modalManager.show(card, labelField, modalManager::closeTop, false);
    }

    /**
     * Edit a goal's description, done-when checklist and (while pending) its
     * date. The whole period is redrawn afterwards, which also moves the goal
     * to its new day if the date changed.
     */
    private void showEditGoalDialog(StudyGoal goal) {
        GoalEditFields fields = new GoalEditFields(goal, goal.getDate(), today());
        if (modalManager != null) {
            VBox card = new VBox(12);
            card.setPadding(new Insets(22));
            card.getStyleClass().add("modal-card");
            card.setMaxWidth(460);
            card.setMaxHeight(Region.USE_PREF_SIZE);

            Label title = new Label("Edit Goal");
            TaskStyleUtils.fontBold(title, 17);
            Label subtitle = new Label("Edit goal planned for "
                    + goal.getDate().format(DateTimeFormatter.ofPattern("MMMM dd, yyyy")));
            TaskStyleUtils.textColor(subtitle, TaskStyleUtils.COLOR_MUTED);

            Button cancelBtn = new Button("Cancel");
            cancelBtn.getStyleClass().addAll("btn-cancel", "btn-modal");
            cancelBtn.setOnAction(e -> modalManager.closeTop());

            Button saveBtn = new Button("Save");
            saveBtn.getStyleClass().addAll("btn-primary", "btn-modal");
            saveBtn.setOnAction(e -> {
                try {
                    fields.save(studyService, goal);
                    modalManager.closeTop();
                    notifySuccess("Goal updated.");
                    refreshAfterMutation();
                } catch (Exception ex) {
                    fields.showError(ex.getMessage());
                }
            });

            HBox buttons = new HBox(10, cancelBtn, saveBtn);
            buttons.setAlignment(Pos.CENTER_RIGHT);
            card.getChildren().addAll(title, subtitle, fields.view(), buttons);
            ScrollPane wrapper = new ScrollPane(card);
            wrapper.setFitToWidth(true);
            wrapper.getStyleClass().add("transparent-bg");
            wrapper.setMaxWidth(480);
            wrapper.setMaxHeight(600);
            modalManager.show(wrapper, null, modalManager::closeTop, false);
            return;
        }
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.initOwner(this.getScene() != null ? this.getScene().getWindow() : null);
        dialog.setTitle("Edit Goal");
        dialog.setHeaderText("Edit goal planned for "
                + goal.getDate().format(DateTimeFormatter.ofPattern("MMMM dd, yyyy")));

        DialogPane pane = dialog.getDialogPane();
        pane.getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        pane.setContent(fields.view());

        // Consuming the action keeps the dialog open when the fields do not validate.
        pane.lookupButton(ButtonType.OK).addEventFilter(ActionEvent.ACTION, ev -> {
            try {
                fields.save(studyService, goal);
            } catch (Exception ex) {
                fields.showError(ex.getMessage());
                ev.consume();
            }
        });

        dialog.showAndWait().filter(bt -> bt == ButtonType.OK).ifPresent(bt -> refreshAfterMutation());
    }

    static String formatGoalAttemptSummary(StudyGoal goal) {
        return formatGoalAttemptSummary(goal, StudySession.countByGoalId(goal.getId()));
    }

    static String formatGoalAttemptSummary(StudyGoal goal, long sessions) {
        String summary = "Attempt " + goal.getAttemptNumber() + " planned for " + goal.getDate();
        if (sessions > 0) {
            summary += " | Goal: " + sessions + (sessions == 1 ? " linked session" : " linked sessions")
                    + " across all attempts (including incomplete)";
        }
        if (goal.getStatus() == StudyGoal.GoalStatus.ABANDONED) {
            summary += " | goal dropped";
        }
        return summary + TaskStyleUtils.criteriaProgress(goal.getCriteria());
    }

    private VBox createStudySessionBox(StudySession session, Map<String, StudyGoal> dayGoalsById) {
        VBox sessionBox = new VBox(8);
        sessionBox.setPadding(new Insets(12));
        sessionBox.getStyleClass().add("cal-session-card");

        // Time and duration
        String startTime = session.getStartTime() != null ?
            session.getStartTime().format(DateTimeFormatter.ofPattern("HH:mm")) : "Unknown";
        String endTime = session.getEndTime() != null ?
            session.getEndTime().format(DateTimeFormatter.ofPattern("HH:mm")) : "Unknown";

        Label timeLabel = new Label(startTime + " - " + endTime + " (" + session.getDurationMinutes() + " min)");
        timeLabel.setGraphic(TaskStyleUtils.iconLabel("⏰", 12));
        TaskStyleUtils.fontBold(timeLabel, 12);

        // Focus and points
        Label focusLabel = new Label("Focus: " + "★".repeat(session.getFocusLevel()) + "☆".repeat(5 - session.getFocusLevel()) + " (" + session.getFocusLevel() + "/5)");
        focusLabel.setGraphic(TaskStyleUtils.iconLabel("◎", 11));
        TaskStyleUtils.fontNormal(focusLabel, 11);
        TaskStyleUtils.textColor(focusLabel, TaskStyleUtils.COLOR_WARNING);

        Label pointsLabel = new Label(session.getPointsEarned() + " points earned");
        pointsLabel.setGraphic(TaskStyleUtils.iconLabel("♦", 11));
        TaskStyleUtils.fontNormal(pointsLabel, 11);
        TaskStyleUtils.textColor(pointsLabel, TaskStyleUtils.COLOR_SUCCESS);

        sessionBox.getChildren().addAll(timeLabel, focusLabel, pointsLabel);

        // What this session was working on
        Label linkLabel = TaskStyleUtils.sessionLinkLabel(session, dayGoalsById, tasksById);
        if (linkLabel != null) {
            sessionBox.getChildren().add(linkLabel);
        }

        // Subject and topic if available
        if (session.getSubject() != null && !session.getSubject().trim().isEmpty()) {
            Label subjectLabel = new Label("📖 Subject: " + session.getSubject());
            TaskStyleUtils.fontNormal(subjectLabel, 11);
            sessionBox.getChildren().add(subjectLabel);
        }

        // Action buttons
        HBox actionBox = new HBox(8);
        actionBox.setAlignment(Pos.CENTER_RIGHT);

        Button detailsBtn = new Button("Details");
        detailsBtn.getStyleClass().addAll("btn-primary", "btn-small");
        detailsBtn.setOnAction(e -> SessionDetailsModal.show(
                session, dayGoalsById, tasksById, appNavigator, modalManager, null, null));

        Button deleteBtn = new Button("Delete");
        deleteBtn.setGraphic(TaskStyleUtils.iconLabel("✕", 12));
        deleteBtn.getStyleClass().addAll("btn-danger", "btn-small");
        deleteBtn.setOnAction(e -> {
            if (modalManager != null) {
                modalManager.confirm(
                        "Delete Study Session",
                        "Are you sure you want to delete this study session?",
                        "Delete",
                        "btn-danger",
                        () -> {
                            studyService.deleteStudySession(session.getId());
                            notifySuccess("Session deleted.");
                            appNavigator.notifySessionDeleted(session.getId());
                            refresh();
                        });
                return;
            }
            Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION);
            confirmation.initOwner(sessionBox.getScene() != null ? sessionBox.getScene().getWindow() : null);
            confirmation.setTitle("Delete Study Session");
            confirmation.setHeaderText("Are you sure you want to delete this study session?");

            confirmation.showAndWait().ifPresent(response -> {
                if (response == ButtonType.OK) {
                    studyService.deleteStudySession(session.getId());
                    appNavigator.notifySessionDeleted(session.getId());
                    refresh();
                }
            });
        });

        actionBox.getChildren().addAll(detailsBtn, deleteBtn);
        sessionBox.getChildren().add(actionBox);
        sessionBox.setCursor(javafx.scene.Cursor.HAND);
        sessionBox.setOnMouseClicked(e -> {
            if (e.getButton() == javafx.scene.input.MouseButton.PRIMARY && !isClickInsideButton(e.getTarget(), sessionBox)) {
                SessionDetailsModal.show(session, dayGoalsById, tasksById, appNavigator, modalManager, null, null);
            }
        });

        return sessionBox;
    }

    private static boolean isClickInsideButton(Object target, Node boundary) {
        if (!(target instanceof Node node)) {
            return false;
        }
        for (Node current = node; current != null && current != boundary; current = current.getParent()) {
            if (current instanceof ButtonBase) {
                return true;
            }
        }
        return false;
    }

    /**
     * Shows a dialog to add a new study goal for the specified date.
     * Works for today and future dates to enable planning ahead.
     *
     * @param date the date to add the goal for
     * @param task task to link the goal to up front, e.g. one dropped onto the day; may be {@code null}
     */
    private void showAddGoalDialog(LocalDate date, Task task) {
        boolean isFutureDate = date.isAfter(today());

        Label instructionLabel = new Label(isFutureDate
            ? "Plan what you want to study on this day:"
            : "What do you want to study today?");
        TaskStyleUtils.fontNormal(instructionLabel, 12);

        TextArea goalTextArea = new TextArea();
        goalTextArea.setPromptText("e.g., Complete Chapter 5, Practice 10 problems, Review notes from class...");
        goalTextArea.setPrefRowCount(3);
        goalTextArea.setWrapText(true);

        Label criteriaLabel = new Label(TaskStyleUtils.CRITERIA_LABEL);
        TaskStyleUtils.fontBold(criteriaLabel, 12);
        TextArea criteriaArea = TaskStyleUtils.criteriaArea(null);

        Label taskLabel = new Label("Link to task (optional):");
        TaskStyleUtils.fontBold(taskLabel, 12);
        ComboBox<Task> taskCombo = new ComboBox<>();
        taskCombo.setPromptText("None");
        taskCombo.setMaxWidth(Double.MAX_VALUE);
        taskCombo.getItems().add(null);
        taskCombo.getItems().addAll(taskService.getActiveTasks());
        // A late task is DELAYED, which the active list leaves out, but it is
        // exactly the kind of task that gets dropped onto a day to plan.
        if (task != null && taskCombo.getItems().stream().noneMatch(t -> t != null && t.getId().equals(task.getId()))) {
            taskCombo.getItems().add(task);
        }
        taskCombo.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(Task item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? "None" : taskTitle(item));
            }
        });
        taskCombo.setButtonCell(new ListCell<>() {
            @Override
            protected void updateItem(Task item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? "None" : taskTitle(item));
            }
        });
        if (task != null) {
            taskCombo.getItems().stream()
                    .filter(t -> t != null && t.getId().equals(task.getId()))
                    .findFirst()
                    .ifPresent(taskCombo::setValue);
            // Something to accept or type over, so planning a dropped task is one keystroke.
            goalTextArea.setText(task.getTitle());
            goalTextArea.selectAll();
        }

        if (modalManager != null) {
            VBox card = new VBox(10);
            card.setPadding(new Insets(22));
            card.getStyleClass().add("modal-card");
            card.setMaxWidth(480);
            card.setMaxHeight(Region.USE_PREF_SIZE);

            Label title = new Label(isFutureDate ? "Plan Goal" : "Add Goal");
            TaskStyleUtils.fontBold(title, 17);
            Label subtitle = new Label("Add a goal for " + date.format(DAY_TITLE));
            TaskStyleUtils.textColor(subtitle, TaskStyleUtils.COLOR_MUTED);

            Label errorLabel = new Label();
            errorLabel.setWrapText(true);
            errorLabel.setVisible(false);
            errorLabel.setManaged(false);
            TaskStyleUtils.textColor(errorLabel, TaskStyleUtils.COLOR_DANGER);

            Button cancelBtn = new Button("Cancel");
            cancelBtn.getStyleClass().addAll("btn-cancel", "btn-modal");
            cancelBtn.setOnAction(e -> modalManager.closeTop());

            Button addBtn = new Button(isFutureDate ? "Plan Goal" : "Add Goal");
            addBtn.getStyleClass().addAll("btn-primary", "btn-modal");
            addBtn.setDisable(goalTextArea.getText().trim().isEmpty());
            goalTextArea.textProperty().addListener((obs, oldVal, newVal) ->
                    addBtn.setDisable(newVal == null || newVal.trim().isEmpty()));
            addBtn.setOnAction(e -> {
                String goalDescription = goalTextArea.getText().trim();
                if (date.isBefore(today())) {
                    errorLabel.setText(date + " has passed. Plan the goal for today or later.");
                    errorLabel.setVisible(true);
                    errorLabel.setManaged(true);
                    return;
                }
                if (goalDescription.isEmpty()) {
                    return;
                }
                try {
                    Task linkedTask = taskCombo.getValue();
                    studyService.addStudyGoal(goalDescription, date,
                            linkedTask != null ? linkedTask.getId() : null, criteriaArea.getText());
                    requested = requested.withSelection(date);
                    modalManager.closeTop();
                    notifySuccess("Goal planned.");
                    refreshAfterMutation();
                } catch (Exception ex) {
                    errorLabel.setText(ex.getMessage() != null ? ex.getMessage() : "Could not add goal.");
                    errorLabel.setVisible(true);
                    errorLabel.setManaged(true);
                }
            });

            HBox buttons = new HBox(10, cancelBtn, addBtn);
            buttons.setAlignment(Pos.CENTER_RIGHT);

            card.getChildren().addAll(title, subtitle, instructionLabel, goalTextArea,
                    criteriaLabel, criteriaArea, taskLabel, taskCombo, errorLabel, buttons);
            ScrollPane wrapper = new ScrollPane(card);
            wrapper.setFitToWidth(true);
            wrapper.getStyleClass().add("transparent-bg");
            wrapper.setMaxWidth(500);
            wrapper.setMaxHeight(600);
            modalManager.show(wrapper, goalTextArea, modalManager::closeTop, false);
            return;
        }

        Dialog<String> dialog = new Dialog<>();
        dialog.initOwner(this.getScene() != null ? this.getScene().getWindow() : null);
        dialog.setTitle(isFutureDate ? "Plan Goal" : "Add Goal");
        dialog.setHeaderText("Add a goal for " + date.format(DAY_TITLE));

        DialogPane dialogPane = dialog.getDialogPane();
        dialogPane.getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);

        VBox content = new VBox(10);
        content.setPadding(new Insets(20));
        content.getChildren().addAll(instructionLabel, goalTextArea, criteriaLabel, criteriaArea, taskLabel, taskCombo);
        dialogPane.setContent(content);

        // Enable/disable OK button based on input
        Button okButton = (Button) dialogPane.lookupButton(ButtonType.OK);
        okButton.setDisable(goalTextArea.getText().trim().isEmpty());
        goalTextArea.textProperty().addListener((observable, oldValue, newValue) -> {
            okButton.setDisable(newValue.trim().isEmpty());
        });
        dialog.setOnShown(e -> goalTextArea.requestFocus());

        dialog.setResultConverter(dialogButton -> {
            if (dialogButton == ButtonType.OK) {
                return goalTextArea.getText().trim();
            }
            return null;
        });

        dialog.showAndWait().ifPresent(goalDescription -> {
            if (date.isBefore(today())) {
                // The dialog was opened before midnight; goals are never planned into the past.
                showError("Failed to add study goal", date + " has passed. Plan the goal for today or later.");
                refresh();
            } else if (!goalDescription.isEmpty()) {
                try {
                    Task linkedTask = taskCombo.getValue();
                    studyService.addStudyGoal(goalDescription, date,
                            linkedTask != null ? linkedTask.getId() : null, criteriaArea.getText());
                    requested = requested.withSelection(date);
                    refreshAfterMutation();
                } catch (Exception e) {
                    showError("Failed to add study goal", e.getMessage());
                }
            }
        });
    }

    private void refreshAfterMutation() {
        appNavigator.notifyDataChanged();
        refresh();
    }

    private String taskTitle(Task task) {
        return CalendarAgenda.taskTitle(task, tasksById);
    }

    private void notifySuccess(String message) {
        if (toastHost != null) {
            toastHost.success(message);
        }
    }

    private void showError(String header, String message) {
        if (toastHost != null) {
            toastHost.error(header + (message != null && !message.isBlank() ? ": " + message : ""));
            return;
        }
        if (modalManager != null) {
            modalManager.showError(header, message);
            return;
        }
        Alert errorAlert = new Alert(Alert.AlertType.ERROR);
        errorAlert.initOwner(this.getScene() != null ? this.getScene().getWindow() : null);
        errorAlert.setTitle("Error");
        errorAlert.setHeaderText(header);
        errorAlert.setContentText(message);
        errorAlert.showAndWait();
    }

    @Override
    public void onNewAction() {
        LocalDate selectedDate = displayed.selectedDate();
        LocalDate target = !selectedDate.isBefore(today()) ? selectedDate : today();
        showAddGoalDialog(target, null);
    }

    @Override
    public void updateDisplay() {
        logger.debug("CalendarViewPanel.updateDisplay() called for {} around {}", requested.mode(), requested.anchor());
        refresh();
    }

    @Override
    public void saveLayoutPreferences() {
        if (uiPreferences != null && mainSplitPane != null && !mainSplitPane.getDividers().isEmpty()) {
            double pos = mainSplitPane.getDividers().getFirst().getPosition();
            if (Double.isFinite(pos) && pos > 0.05 && pos < 0.95) {
                uiPreferences.setDividerPosition(UiPreferences.DIVIDER_CALENDAR, pos);
            }
        }
    }

    @Override
    public Node getView() {
        return this;
    }
}
