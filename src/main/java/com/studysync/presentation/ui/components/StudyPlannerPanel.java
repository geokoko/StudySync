
package com.studysync.presentation.ui.components;

import com.studysync.domain.service.StudyService;
import com.studysync.domain.service.StudySessionEnd;
import com.studysync.domain.service.DateTimeService;
import com.studysync.domain.service.TaskService;
import com.studysync.domain.entity.StudyGoal;
import com.studysync.domain.entity.StudySession;
import com.studysync.domain.entity.DailyReflection;
import com.studysync.domain.entity.Task;
import com.studysync.domain.valueobject.TaskStatus;
import com.studysync.presentation.ui.AppNavigator;
import com.studysync.presentation.ui.ModalManager;
import com.studysync.presentation.ui.ToastHost;
import com.studysync.presentation.ui.UiPreferences;
import javafx.animation.PauseTransition;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.Node;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.scene.input.DataFormat;
import javafx.scene.input.TransferMode;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import javafx.animation.Timeline;
import javafx.animation.KeyFrame;
import javafx.util.Duration;
import java.util.function.Consumer;

/** Daily goals and available work, with the live session always in reach. */
public class StudyPlannerPanel extends BorderPane implements RefreshablePanel {

    private final StudyService studyService;
    private final DateTimeService dateTimeService;
    private final TaskService taskService;

    private final Consumer<Node> showModal;
    private final Runnable closeModal;
    private final ModalManager modalManager;
    private final ToastHost toastHost;
    private final Runnable onSessionStateChanged;
    private final UiPreferences uiPreferences;
    private final AppNavigator appNavigator;
    private final TaskCompletionFlow taskCompletionFlow;
    private final ReflectionEditor reflectionEditor;

    // Navigation state — the date currently displayed in the planner
    private LocalDate displayDate;

    // Live-session state
    private StudySession currentSession;
    private Timeline sessionTimer;
    private TitledPane liveNotesPane;
    private final PauseTransition sessionNotesAutosave = new PauseTransition(Duration.seconds(1.5));
    private String savedSessionText = "";
    private boolean populatingSessionNotes;

    private GoalListAgenda.Group goalGroup = GoalListAgenda.Group.TASK;
    private GoalListAgenda.Sort goalSort = GoalListAgenda.Sort.STATUS;
    // Task IDs survive refreshes and renames; null is the "No task" group.
    private final Set<String> collapsedGoalTaskIds = new HashSet<>();

    // UI containers that get rebuilt on navigation
    private FlowPane attemptOverviewContainer;
    private FlowPane scheduledContainer;
    private VBox goalsContainer;
    private VBox needsPlanContainer;
    private Label needsPlanHint;
    private VBox unlinkedRetriesContainer;
    private Label goalsTitle;
    private Label sessionsTitle;
    private final Label plannerError = new Label();
    private Map<String, Task> tasksById = Map.of();
    private Map<String, StudyGoal> displayDateGoalsById = Map.of();
    private Map<String, PlannerAgenda.Entry> planningEntries = Map.of();
    private String lastSessionTimerText;
    private Boolean lastSessionTimerActive;
    private final List<Button> goalSessionButtons = new ArrayList<>();
    private static final DataFormat PLAN_DRAG = new DataFormat("application/x-studysync-planner-entry");
    private static final PseudoClass DROP = PseudoClass.getPseudoClass("drop");
    private static final double PLAN_TILE_WIDTH = 132;
    private static final double PLAN_TILE_HEIGHT = 92;
    private List<StudyGoal> displayDateAttempts = List.of();
    private FlowPane sessionsFlowPane;
    private TextArea reflectionArea;
    private ProgressBar dailyProgressBar;
    private Label progressLabel;
    private Label dateNavLabel;
    private final Label dateNavIcon = TaskStyleUtils.iconLabel("\u25A6", 22);
    private TextArea sessionTextArea;
    private Button startSessionBtn;
    private Button endSessionBtn;
    private Label sessionStatusLabel;
    private Label sessionLinkLabel;
    private ComboBox<Object> sessionLinkCombo;
    private SplitPane mainSplitPane;

    // ──────────────────────────────────────────────
    // CONSTRUCTION
    // ──────────────────────────────────────────────

    public StudyPlannerPanel(StudyService studyService, DateTimeService dateTimeService,
                             TaskService taskService,
                             Consumer<Node> showModal, Runnable closeModal) {
        this(studyService, dateTimeService, taskService, showModal, closeModal, true);
    }

    public StudyPlannerPanel(StudyService studyService, DateTimeService dateTimeService,
                             TaskService taskService,
                             Consumer<Node> showModal, Runnable closeModal,
                             boolean loadImmediately) {
        this(studyService, dateTimeService, taskService, showModal, closeModal,
                null, null, null, loadImmediately);
    }

    public StudyPlannerPanel(StudyService studyService, DateTimeService dateTimeService,
                             TaskService taskService,
                             Consumer<Node> showModal, Runnable closeModal,
                             ModalManager modalManager, ToastHost toastHost,
                             Runnable onSessionStateChanged, boolean loadImmediately) {
        this(studyService, dateTimeService, taskService, showModal, closeModal,
                modalManager, toastHost, onSessionStateChanged, null, AppNavigator.noOp(), loadImmediately);
    }

    public StudyPlannerPanel(StudyService studyService, DateTimeService dateTimeService,
                             TaskService taskService,
                             Consumer<Node> showModal, Runnable closeModal,
                             ModalManager modalManager, ToastHost toastHost,
                             Runnable onSessionStateChanged, UiPreferences uiPreferences,
                             AppNavigator appNavigator, boolean loadImmediately) {
        this.studyService = studyService;
        this.dateTimeService = dateTimeService;
        this.taskService = taskService;
        this.showModal = showModal;
        this.closeModal = closeModal;
        this.modalManager = modalManager;
        this.toastHost = toastHost;
        this.onSessionStateChanged = onSessionStateChanged;
        this.uiPreferences = uiPreferences;
        this.appNavigator = appNavigator != null ? appNavigator : AppNavigator.noOp();
        this.taskCompletionFlow = new TaskCompletionFlow(
                studyService, taskService, dateTimeService, modalManager, showModal, closeModal);
        this.reflectionEditor = new ReflectionEditor(studyService, this.appNavigator::notifyDataChanged);
        this.displayDate = dateTimeService.getCurrentDate();

        VBox mainContent = new VBox(20);
        mainContent.setPadding(new Insets(20));
        mainContent.getStyleClass().add("panel-bg");

        ScrollPane scroll = new ScrollPane(mainContent);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scroll.getStyleClass().add("tab-content-area");
        setCenter(scroll);
        getStyleClass().add("panel-bg");
        createSessionBar();
        initializeComponents(mainContent);
        sessionNotesAutosave.setOnFinished(e -> flushLiveSessionNotes());

        dateTimeService.addDateChangeListener(this::onDateChanged);
        if (loadImmediately) {
            updateDisplay();
        }
    }

    // ──────────────────────────────────────────────
    // LAYOUT INITIALIZATION
    // ──────────────────────────────────────────────

    private void initializeComponents(VBox mainContent) {
        createHeader(mainContent);

        VBox goals = new VBox(12);
        goals.setMinWidth(0);
        goals.getStyleClass().addAll("section-card", "planner-goals");
        goals.setPadding(new Insets(20));
        goalsTitle = new Label();
        TaskStyleUtils.fontBold(goalsTitle, 18);
        Button addGoal = new Button("+ Add goal");
        addGoal.getStyleClass().addAll("btn-purple", "btn-small");
        addGoal.setOnAction(event -> showAddGoalDialog(null));
        Region goalsHeaderSpacer = new Region();
        HBox.setHgrow(goalsHeaderSpacer, Priority.ALWAYS);
        HBox goalsHeader = new HBox(10, goalsTitle, goalsHeaderSpacer, addGoal);
        goalsHeader.setAlignment(Pos.CENTER_LEFT);
        goalsContainer = new VBox(16);
        unlinkedRetriesContainer = new VBox(8);
        goals.getChildren().addAll(goalsHeader, createGoalListToolbar(), goalsContainer, unlinkedRetriesContainer);
        installPlanningDropTarget(goals);

        VBox goalsColumn = new VBox(goals);
        goalsColumn.setMinWidth(0);
        goalsColumn.setPadding(new Insets(0, 10, 0, 0));

        VBox sidebar = new VBox(20);
        sidebar.setMinWidth(0);
        sidebar.setPadding(new Insets(0, 0, 0, 10));
        VBox needsPlan = new VBox(10);
        needsPlan.setPadding(new Insets(20));
        needsPlan.getStyleClass().add("section-card");
        Label title = new Label("Needs a plan");
        TaskStyleUtils.fontBold(title, 18);
        needsPlanHint = mutedLabel("");
        needsPlanHint.setMinHeight(Region.USE_PREF_SIZE);
        needsPlanContainer = new VBox(14);
        needsPlan.getChildren().addAll(title, needsPlanHint, needsPlanContainer);
        sidebar.getChildren().add(needsPlan);
        createSessionSection(sidebar);

        mainSplitPane = new SplitPane(goalsColumn, sidebar);
        mainSplitPane.setMinWidth(0);
        mainSplitPane.getStyleClass().add("transparent-bg");
        double initialDivider = uiPreferences != null
                ? uiPreferences.getDividerPosition(UiPreferences.DIVIDER_PLANNER, 0.56) : 0.56;
        mainSplitPane.setDividerPositions(initialDivider);
        mainContent.getChildren().add(mainSplitPane);
        createReflectionSection(mainContent);
    }

    /** Header: date navigation + progress bar. */
    private void createHeader(VBox mainContent) {
        VBox header = new VBox(10);
        header.setAlignment(Pos.CENTER);

        // Date navigation row
        HBox navRow = new HBox(12);
        navRow.setAlignment(Pos.CENTER);

        Button prevBtn = new Button();
        prevBtn.setGraphic(TaskStyleUtils.iconLabel("\u25C0", 14));
        prevBtn.setAccessibleText("Previous day");
        prevBtn.getStyleClass().add("btn-primary");
        prevBtn.setOnAction(e -> navigateToDate(displayDate.minusDays(1)));

        dateNavLabel = new Label();
        TaskStyleUtils.fontBold(dateNavLabel, 22);
        dateNavLabel.setMinWidth(0);
        dateNavLabel.setWrapText(true);
        dateNavLabel.setAlignment(Pos.CENTER);

        Button nextBtn = new Button();
        nextBtn.setGraphic(TaskStyleUtils.iconLabel("\u25B6", 14));
        nextBtn.setAccessibleText("Next day");
        nextBtn.getStyleClass().add("btn-primary");
        nextBtn.setOnAction(e -> navigateToDate(displayDate.plusDays(1)));

        Button todayBtn = new Button();
        todayBtn.setGraphic(TaskStyleUtils.iconLabel("\u00BB", 14));
        todayBtn.setText("Today");
        todayBtn.getStyleClass().add("btn-success");
        todayBtn.setOnAction(e -> navigateToDate(dateTimeService.getCurrentDate()));

        navRow.getChildren().addAll(prevBtn, dateNavLabel, nextBtn, todayBtn);

        scheduledContainer = new FlowPane(8, 6);
        scheduledContainer.setAlignment(Pos.CENTER);
        scheduledContainer.getStyleClass().add("plan-scheduled");

        dailyProgressBar = new ProgressBar(0);
        dailyProgressBar.setPrefWidth(300);
        dailyProgressBar.getStyleClass().add("planner-progress");

        progressLabel = new Label("Daily Progress: 0%");
        TaskStyleUtils.fontSemiBold(progressLabel, 14);

        attemptOverviewContainer = new FlowPane(10, 8);
        attemptOverviewContainer.setAlignment(Pos.CENTER);
        plannerError.setWrapText(true);
        TaskStyleUtils.textColor(plannerError, TaskStyleUtils.COLOR_DANGER);
        plannerError.setVisible(false);
        plannerError.setManaged(false);
        header.getChildren().addAll(navRow, scheduledContainer, dailyProgressBar, progressLabel, attemptOverviewContainer, plannerError);
        mainContent.getChildren().add(header);
    }

    /** Group and sort controls for the goal list; the rules are in {@link GoalListAgenda}. */
    private FlowPane createGoalListToolbar() {
        Label groupLabel = new Label("Group:");
        TaskStyleUtils.fontBold(groupLabel, 12);
        ComboBox<GoalListAgenda.Group> groupCombo = new ComboBox<>();
        groupCombo.getItems().addAll(GoalListAgenda.Group.values());
        groupCombo.setValue(goalGroup);
        groupCombo.setAccessibleText("Group goals by");
        groupCombo.valueProperty().addListener((obs, old, value) -> {
            goalGroup = value;
            updateTasksDisplay();
        });

        Label sortLabel = new Label("Sort:");
        TaskStyleUtils.fontBold(sortLabel, 12);
        ComboBox<GoalListAgenda.Sort> sortCombo = new ComboBox<>();
        sortCombo.getItems().addAll(GoalListAgenda.Sort.values());
        sortCombo.setValue(goalSort);
        sortCombo.setAccessibleText("Sort goals by");
        sortCombo.valueProperty().addListener((obs, old, value) -> {
            goalSort = value;
            updateTasksDisplay();
        });

        FlowPane toolbar = new FlowPane(8, 6, groupLabel, groupCombo, sortLabel, sortCombo);
        toolbar.setAlignment(Pos.CENTER_LEFT);
        FlowPane.setMargin(sortLabel, new Insets(0, 0, 0, 8));
        return toolbar;
    }

    private void createSessionBar() {
        // An HBox, not a FlowPane: a FlowPane is at least as wide as its widest child's
        // preferred width, so a long goal name would set the whole planner's minimum width.
        HBox bar = new HBox(12);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("planner-session-bar");
        startSessionBtn = new Button("Start Session");
        startSessionBtn.getStyleClass().add("btn-success");
        endSessionBtn = new Button("Stop");
        endSessionBtn.getStyleClass().add("btn-danger");
        sessionStatusLabel = new Label("No active session");
        TaskStyleUtils.fontSemiBold(sessionStatusLabel, 14);
        // One line, so a long goal cannot push the planner out of the window;
        // the tooltip has the full text.
        sessionLinkLabel = new Label();
        sessionLinkLabel.setMinWidth(0);
        sessionLinkLabel.setMaxWidth(420);
        sessionLinkCombo = new ComboBox<>();
        sessionLinkCombo.setPromptText("Link to (optional)");
        sessionLinkCombo.setPrefWidth(260);
        sessionLinkCombo.setCellFactory(lv -> sessionLinkCell());
        sessionLinkCombo.setButtonCell(sessionLinkCell());
        sessionLinkCombo.setOnShowing(event -> populateSessionLinkCombo(sessionLinkCombo));
        startSessionBtn.setOnAction(event -> startSession(sessionLinkCombo.getValue()));
        endSessionBtn.setOnAction(event -> openEndSessionModal(null, null));
        bar.getChildren().addAll(sessionStatusLabel, sessionLinkLabel, sessionLinkCombo, startSessionBtn, endSessionBtn);
        setTop(bar);
    }

    private void startSession(Object link) {
        if (hasActiveSession()) {
            return; // one session at a time; Stop ends the running one
        }
        try {
            String goalId = null;
            String taskId = null;
            // Re-read links: a deleted selection must not violate a session FK.
            if (link instanceof StudyGoal goal) {
                StudyGoal saved = StudyGoal.findById(goal.getId()).orElse(null);
                if (saved != null) {
                    goalId = saved.getId();
                    taskId = saved.getTaskId();
                }
            } else if (link instanceof Task task) {
                taskId = task.getId();
            }
            if (taskId != null && Task.findById(taskId).isEmpty()) {
                taskId = null;
            }
            currentSession = studyService.startStudySession(goalId, taskId);
            sessionLinkCombo.setValue(null);
            setSessionNotesText("");
            startSessionTimer();
            syncSessionControls();
            updateSessionsDisplay();
            notifySessionStateChanged();
        } catch (Exception ex) {
            showPlannerError("Could not start session: " + ex.getMessage());
        }
    }

    private void createSessionSection(VBox sidebar) {
        VBox section = new VBox(12);
        section.setPadding(new Insets(20));
        section.getStyleClass().add("section-card");
        sessionsTitle = new Label();
        TaskStyleUtils.fontBold(sessionsTitle, 18);
        sessionTextArea = new TextArea();
        sessionTextArea.setPromptText("Write your session notes, thoughts, or study content here…");
        sessionTextArea.setPrefRowCount(3);
        sessionTextArea.setWrapText(true);
        sessionTextArea.textProperty().addListener((obs, oldVal, newVal) -> {
            if (populatingSessionNotes || !hasActiveSession()) {
                return;
            }
            sessionNotesAutosave.playFromStart();
        });
        sessionTextArea.focusedProperty().addListener((obs, wasFocused, focused) -> {
            if (!focused) {
                flushLiveSessionNotes();
            }
        });
        liveNotesPane = new TitledPane("Live session notes", sessionTextArea);
        liveNotesPane.setExpanded(false);
        liveNotesPane.setAnimated(false);
        sessionsFlowPane = new FlowPane(10, 10);
        section.getChildren().addAll(sessionsTitle, liveNotesPane, sessionsFlowPane);
        sidebar.getChildren().add(section);
    }

    private void createReflectionSection(VBox mainContent) {
        VBox reflectionSection = new VBox(12);
        reflectionSection.getStyleClass().add("section-card");
        reflectionSection.setPadding(new Insets(20));

        Label reflectionTitle = new Label("Daily Reflection");
        TaskStyleUtils.fontBold(reflectionTitle, 18);

        Region headerSpacer = new Region();
        HBox.setHgrow(headerSpacer, Priority.ALWAYS);
        HBox reflectionHeader = new HBox(10, reflectionTitle, headerSpacer);
        reflectionHeader.setAlignment(Pos.CENTER_LEFT);
        if (appNavigator != AppNavigator.noOp()) {
            Hyperlink openInDiary = new Hyperlink("Open in Diary");
            openInDiary.setPadding(Insets.EMPTY);
            TaskStyleUtils.fontSemiBold(openInDiary, 12);
            openInDiary.setOnAction(e -> {
                if (reflectionEditor.flush()) {
                    appNavigator.openDiaryDate(displayDate);
                }
            });
            reflectionHeader.getChildren().add(openInDiary);
        }

        reflectionArea = reflectionEditor.getTextArea();
        reflectionArea.setPromptText("What helped you focus today? What distracted you? One thing to improve tomorrow?");
        reflectionArea.setPrefRowCount(4);

        Region footerSpacer = new Region();
        HBox.setHgrow(footerSpacer, Priority.ALWAYS);
        HBox reflectionFooter = new HBox(10, reflectionEditor.getWordCountLabel(), footerSpacer,
                reflectionEditor.getStatusLabel());
        reflectionFooter.setAlignment(Pos.CENTER_LEFT);

        reflectionSection.getChildren().addAll(reflectionHeader, reflectionArea, reflectionFooter);
        mainContent.getChildren().add(reflectionSection);
    }

    // ──────────────────────────────────────────────
    // TASKS DISPLAY
    // ──────────────────────────────────────────────

    private void updateTasksDisplay() {
        tasksById = new LinkedHashMap<>();
        taskService.getTasks().forEach(task -> tasksById.putIfAbsent(task.getId(), task));
        displayDateAttempts = getAllAttemptsForDisplayDate();
        displayDateGoalsById = new LinkedHashMap<>();
        displayDateAttempts.forEach(goal -> displayDateGoalsById.putIfAbsent(goal.getId(), goal));
        updateAttemptOverview();
        goalsTitle.setText(displayDate.equals(dateTimeService.getCurrentDate()) ? "Today's Goals" : "Goals");
        goalsContainer.getChildren().clear();
        goalSessionButtons.clear();
        List<StudyGoal> active = displayDateAttempts.stream()
                .filter(goal -> !goal.isDropped() && !goal.isDroppedAttempt()).toList();
        boolean byTask = goalGroup == GoalListAgenda.Group.TASK;
        GoalListAgenda.build(active, tasksById, goalGroup, goalSort).forEach(section -> {
            VBox group = new VBox(8);
            if (!byTask && section.title() != null) {
                group.getChildren().add(goalGroupHeader(section));
            }
            section.goals().forEach(goal ->
                    group.getChildren().add(buildGoalRow(goal, tasksById.get(goal.getTaskId()), !byTask)));
            goalsContainer.getChildren().add(byTask ? taskGoalGroup(section, group) : group);
        });
        List<StudyGoal> dropped = displayDateAttempts.stream()
                .filter(goal -> goal.isDropped() || goal.isDroppedAttempt()).toList();
        if (!dropped.isEmpty()) {
            VBox history = new VBox(8);
            dropped.forEach(goal ->
                    history.getChildren().add(buildGoalRow(goal, tasksById.get(goal.getTaskId()), true)));
            TitledPane section = new TitledPane("Dropped (" + dropped.size() + ")", history);
            section.setExpanded(false);
            goalsContainer.getChildren().add(section);
        }
        if (displayDateAttempts.isEmpty()) {
            goalsContainer.getChildren().add(mutedLabel("No goals planned for this day. Add a goal or drag work here."));
        }

        LocalDate today = dateTimeService.getCurrentDate();
        // Missed goals can be retried on today or any later day, never on a past one.
        List<StudyGoal> retryableGoals = displayDate.isBefore(today) ? List.of() : StudyGoal.findDelayedAndNotReplanned();
        PlannerAgenda.Plan plan = PlannerAgenda.build(displayDate, today,
                new ArrayList<>(tasksById.values()), displayDateAttempts,
                retryableGoals,
                displayDate.equals(today) ? taskService.getMissedRecurringOccurrences(today) : List.of(),
                taskService::isRecurringOccurrence);
        planningEntries = new LinkedHashMap<>();
        plan.entries().forEach(entry -> planningEntries.put(entry.key(), entry));
        needsPlanContainer.getChildren().clear();
        unlinkedRetriesContainer.getChildren().clear();
        String taskHint = "Drag a task into " + goalsTitle.getText() + ", or double-click it, to plan it.";
        needsPlanHint.setText(taskHint + " Tasks stay here so you can plan more goals.");
        if (!plan.taskless().isEmpty()) {
            TilePane retries = planTiles();
            // Already in the goals column, so there is nowhere to drag it.
            plan.taskless().forEach(entry -> retries.getChildren().add(
                    buildPlanningTile(entry, "Double-click or press Enter to plan a retry.", null)));
            unlinkedRetriesContainer.getChildren().addAll(
                    mutedLabel("Missed goals without a task · ready to retry"), retries);
        }
        plan.needed().forEach(block -> needsPlanContainer.getChildren().add(buildPlanningBlock(block, taskHint)));
        if (!plan.comingUp().isEmpty()) {
            Label comingUp = new Label("Coming up");
            comingUp.setMaxWidth(Double.MAX_VALUE);
            comingUp.getStyleClass().add("plan-section-heading");
            TaskStyleUtils.fontBold(comingUp, 14);
            TaskStyleUtils.textColor(comingUp, TaskStyleUtils.COLOR_MUTED);
            needsPlanContainer.getChildren().add(comingUp);
            plan.comingUp().forEach(block ->
                    needsPlanContainer.getChildren().add(buildPlanningBlock(block, taskHint)));
        }
        if (needsPlanContainer.getChildren().isEmpty()) {
            needsPlanContainer.getChildren().add(mutedLabel("No tasks to plan for this day."));
        }
        updateScheduled(today, taskHint);
        syncSessionControls();
    }

    /**
     * The recurring tasks scheduled on the selected day, under the date: each one's chip says
     * whether that day's occurrence is planned, done or still open; the rules are in
     * {@link PlannerAgenda#scheduled}. An active task's chip plans it like its Needs a plan tile.
     */
    private void updateScheduled(LocalDate today, String hint) {
        List<PlannerAgenda.Scheduled> scheduled = PlannerAgenda.scheduled(displayDate, today,
                new ArrayList<>(tasksById.values()), displayDateAttempts, taskService::isRecurringOccurrence);
        Label heading = new Label((displayDate.equals(today) ? "Scheduled today" : "Scheduled") + ":");
        heading.setGraphic(TaskStyleUtils.iconLabel("\uD83D\uDD01", 13));
        TaskStyleUtils.fontBold(heading, 13);
        scheduledContainer.getChildren().setAll(heading);
        if (scheduled.isEmpty()) {
            Label none = mutedLabel("no recurring tasks");
            scheduledContainer.getChildren().add(none);
            return;
        }
        for (PlannerAgenda.Scheduled item : scheduled) {
            Task task = item.task();
            PlannerAgenda.Entry entry = planningEntries.get(item.key());
            Runnable plan = !CalendarAgenda.isActive(task.getStatus()) ? null
                    : entry != null ? () -> planEntry(entry) : () -> showAddGoalDialog(task);
            scheduledContainer.getChildren().add(PlanningRow.chip(scheduledMark(item.state()), item.title(),
                    item.detail(), scheduledColor(item.state()), hint, entry != null ? PLAN_DRAG : null,
                    item.key(), plan));
        }
    }

    private static String scheduledMark(PlannerAgenda.Occurrence state) {
        return switch (state) {
            case NOT_PLANNED -> "\u25CB";
            case PLANNED -> "\u25D0";
            case DONE -> "\u2713";
            case MISSED -> "\u2717";
            case DROPPED -> "\u2013";
        };
    }

    private static String scheduledColor(PlannerAgenda.Occurrence state) {
        return switch (state) {
            case NOT_PLANNED -> TaskStyleUtils.DUE_TODAY_COLOR;
            case PLANNED -> TaskStyleUtils.COLOR_PRIMARY;
            case DONE -> TaskStyleUtils.COLOR_SUCCESS;
            case MISSED -> TaskStyleUtils.COLOR_DANGER;
            case DROPPED -> TaskStyleUtils.COLOR_MUTED;
        };
    }

    /** A grid of same-size planning tiles; it wraps to the column's width. */
    private static TilePane planTiles() {
        TilePane tiles = new TilePane(8, 8);
        tiles.setPrefTileWidth(PLAN_TILE_WIDTH);
        tiles.setPrefTileHeight(PLAN_TILE_HEIGHT);
        tiles.setTileAlignment(Pos.TOP_LEFT);
        tiles.setPrefColumns(2);
        return tiles;
    }

    /**
     * A family block is headed by its listed parent's plannable row, or by the parent's title
     * when only subtasks are listed; the standalone block is a bare grid.
     */
    private Node buildPlanningBlock(PlannerAgenda.Block block, String hint) {
        TilePane tiles = planTiles();
        block.tiles().forEach(entry -> tiles.getChildren().add(buildPlanningTile(entry, hint, PLAN_DRAG)));
        if (!block.isFamily()) {
            return tiles;
        }
        PlannerAgenda.Entry parent = block.header();
        Node heading;
        if (parent != null) {
            heading = PlanningRow.header(parent.tileTitle(), parent.reason(), reasonColor(parent), hint,
                    PLAN_DRAG, parent.key(), () -> planEntry(parent));
        } else {
            Label title = new Label(block.parent().getTitle());
            title.setWrapText(true);
            title.getStyleClass().add("plan-family-title");
            TaskStyleUtils.fontBold(title, 13);
            heading = title;
        }
        VBox family = new VBox(6, heading, tiles);
        family.getStyleClass().add("plan-family");
        return family;
    }

    private Node buildPlanningTile(PlannerAgenda.Entry entry, String hint, DataFormat dragFormat) {
        return PlanningRow.tile(entry.tileTitle(), entry.title(), entry.reason(), reasonColor(entry), hint,
                dragFormat, entry.key(), () -> planEntry(entry));
    }

    private static String reasonColor(PlannerAgenda.Entry entry) {
        return switch (entry.kind()) {
            case OVERDUE, MISSED -> TaskStyleUtils.OVERDUE_COLOR;
            case DUE -> TaskStyleUtils.DUE_TODAY_COLOR;
            case RETRY -> TaskStyleUtils.retryTextColor();
            case REMINDER -> TaskStyleUtils.REMINDER_COLOR;
            default -> TaskStyleUtils.COLOR_MUTED;
        };
    }

    private void planEntry(PlannerAgenda.Entry entry) {
        if (entry.retries().isEmpty()) {
            showAddGoalDialog(entry.task());
        } else {
            new RetryDialog(entry).refresh(null, false);
        }
    }

    /**
     * The "Plan retry" modal. Every action in it refreshes the planner and brings the dialog back
     * with a notice, so several goals can be handled in one visit; only Done closes it. The frame is
     * built once so a refresh keeps the scroll position; only the notice and rows are rebuilt.
     */
    private final class RetryDialog {
        private final PlannerAgenda.Entry entry;
        /** The day its retries are planned for, fixed when it opens so a midnight date change cannot move them. */
        private final LocalDate target = displayDate;
        private final Label notice = new Label();
        private final VBox rows = new VBox(12);
        private final ScrollPane wrapper;

        RetryDialog(PlannerAgenda.Entry entry) {
            this.entry = entry;
            VBox content = new VBox(12);
            content.setPadding(new Insets(20));
            content.getStyleClass().add("modal-content");
            content.setMaxWidth(560);
            content.setMaxHeight(Region.USE_PREF_SIZE);
            Label title = new Label("Plan retry: " + entry.title());
            title.setWrapText(true);
            TaskStyleUtils.fontBold(title, 16);
            notice.setWrapText(true);
            TaskStyleUtils.fontNormal(notice, 12);

            Button newGoal = new Button("+ New goal");
            newGoal.getStyleClass().add("btn-purple");
            newGoal.setOnAction(event -> showAddGoalDialog(entry.task(),
                    refreshError -> showAfterRefresh("Added a new goal.", false, refreshError), this::reopen));
            Button done = new Button("Done");
            done.getStyleClass().add("btn-primary");
            done.setOnAction(event -> {
                closeModal.run();
                focusPlanningTile(entry.key());
            });
            Region spacer = new Region();
            HBox.setHgrow(spacer, Priority.ALWAYS);

            content.getChildren().addAll(title, mutedLabel(entry.task() != null
                            ? "Try a missed goal again " + retryDay(target) + ", or add a new goal for this task."
                            : "Try this missed goal again " + retryDay(target) + ", or add a new goal."),
                    notice, rows, new HBox(10, newGoal, spacer, done));
            wrapper = new ScrollPane(content);
            wrapper.setFitToWidth(true);
            wrapper.getStyleClass().add("transparent-bg");
            wrapper.setMaxWidth(580);
            wrapper.setMaxHeight(600);
        }

        /** Reload the planner after a change made here, then show the dialog's current retries. */
        void refresh(String message, boolean error) {
            showAfterRefresh(message, error, refreshAfterChange());
        }

        /** A failed reload must not offer actions on stale retry rows or claim the list is empty. */
        void showAfterRefresh(String message, boolean error, String refreshError) {
            if (refreshError == null) {
                show(message, error, true);
                return;
            }
            String failure = refreshError;
            if (message != null) {
                failure = (error ? message + "\n" : "Changes saved. ") + refreshError;
            }
            show(failure, true, false);
        }

        void reopen() {
            refresh(null, false);
        }

        /** Offer retry actions only when the planner's list was successfully refreshed. */
        private void show(String message, boolean error, boolean listAvailable) {
            // The planner rebuilds its entries on refresh; handled goals have left this one.
            PlannerAgenda.Entry current = planningEntries.get(entry.key());
            List<StudyGoal> retries = current == null ? List.of() : current.retries();
            notice.setText(message);
            notice.setVisible(message != null);
            notice.setManaged(message != null);
            notice.setGraphic(TaskStyleUtils.iconLabel(error ? "\u26A0" : "\u2713", 12));
            TaskStyleUtils.textColor(notice, error ? TaskStyleUtils.COLOR_DANGER : TaskStyleUtils.COLOR_SUCCESS);
            rows.getChildren().clear();
            if (!listAvailable) {
                rows.getChildren().add(mutedLabel("Retry list unavailable. Close and reopen this dialog to refresh."));
            } else if (retries.isEmpty()) {
                rows.getChildren().add(mutedLabel("No missed goals left to retry."));
            } else {
                rows.getChildren().setAll(retries.stream().map(goal -> (Node) buildTaskRetryRow(goal, this)).toList());
            }
            if (modalManager != null) {
                if (modalManager.isTopContent(wrapper)) {
                    return;
                }
                if (modalManager.contains(wrapper)) {
                    modalManager.reveal(wrapper);
                    return;
                }
            }
            showModal.accept(wrapper);
        }
    }

    /**
     * Reload the planner after a change that already succeeded. A failure here is reported rather
     * than thrown, so the dialog that made the change still closes or moves on instead of staying
     * open and inviting the same save twice.
     */
    private String refreshAfterChange() {
        appNavigator.notifyDataChanged();
        try {
            updateTasksDisplay();
            updateProgress();
            plannerError.setVisible(false);
            plannerError.setManaged(false);
            return null;
        } catch (Exception ex) {
            String message = "The planner could not refresh: " + ex.getMessage();
            showPlannerError(message);
            return message;
        }
    }

    /**
     * Opening the retry dialog rebuilds the planning tiles, so the one it was opened from has lost
     * keyboard focus; give it to that entry's new tile, if it is still listed.
     */
    private void focusPlanningTile(String key) {
        Stream.of(needsPlanContainer, unlinkedRetriesContainer)
                .flatMap(container -> container.lookupAll(".cal-plan-item").stream())
                .filter(tile -> key.equals(tile.getProperties().get(PlanningRow.KEY)))
                .findFirst().ifPresent(Node::requestFocus);
    }

    private void installPlanningDropTarget(VBox goals) {
        goals.setOnDragOver(event -> {
            if (planningEntries.containsKey(event.getDragboard().getContent(PLAN_DRAG))) {
                event.acceptTransferModes(TransferMode.MOVE);
            }
            event.consume();
        });
        goals.setOnDragEntered(event -> goals.pseudoClassStateChanged(DROP,
                planningEntries.containsKey(event.getDragboard().getContent(PLAN_DRAG))));
        goals.setOnDragExited(event -> goals.pseudoClassStateChanged(DROP, false));
        goals.setOnDragDropped(event -> {
            PlannerAgenda.Entry entry = planningEntries.get(event.getDragboard().getContent(PLAN_DRAG));
            event.setDropCompleted(entry != null);
            goals.pseudoClassStateChanged(DROP, false);
            if (entry != null) {
                Platform.runLater(() -> planEntry(entry));
            }
            event.consume();
        });
    }

    private Label mutedLabel(String text) {
        Label label = new Label(text);
        label.setWrapText(true);
        TaskStyleUtils.fontNormal(label, 12);
        TaskStyleUtils.textColor(label, TaskStyleUtils.COLOR_MUTED);
        return label;
    }

    private void showPlannerError(String message) {
        plannerError.setText(message);
        plannerError.setVisible(true);
        plannerError.setManaged(true);
    }

    private void updateAttemptOverview() {
        if (attemptOverviewContainer == null) {
            return;
        }
        attemptOverviewContainer.getChildren().clear();

        List<StudyGoal> attempts = displayDateAttempts;
        long pending = attempts.stream()
                .filter(goal -> goal.getAttemptOutcome() == StudyGoal.AttemptOutcome.PENDING)
                .count();
        long achieved = attempts.stream().filter(StudyGoal::isAchieved).count();
        long dropped = attempts.stream().filter(StudyGoal::isDroppedAttempt).count();
        long missed = attempts.stream()
                .filter(goal -> goal.getAttemptOutcome() == StudyGoal.AttemptOutcome.MISSED)
                .count();
        long retrying = attempts.stream()
                .filter(goal -> goal.getAttemptOutcome() == StudyGoal.AttemptOutcome.PENDING
                        && goal.getMissedAttemptCount() > 0)
                .count();
        int score = (int) (achieved - missed);

        attemptOverviewContainer.getChildren().addAll(
                createAttemptMetricCard("Goal net", String.format("%+d", score),
                        TaskStyleUtils.COLOR_PURPLE, TaskStyleUtils.TINT_PURPLE, true),
                createAttemptMetricCard("Goals", String.valueOf(attempts.size() - dropped),
                        TaskStyleUtils.COLOR_PRIMARY, TaskStyleUtils.TINT_NEUTRAL, false),
                createAttemptMetricCard("Pending", String.valueOf(pending),
                        TaskStyleUtils.COLOR_PRIMARY, TaskStyleUtils.TINT_NEUTRAL, false),
                createAttemptMetricCard("Retry", String.valueOf(retrying),
                        TaskStyleUtils.COLOR_ORANGE, TaskStyleUtils.TINT_NEUTRAL, false),
                createAttemptMetricCard("Done", String.valueOf(achieved),
                        TaskStyleUtils.COLOR_SUCCESS, TaskStyleUtils.TINT_NEUTRAL, false),
                createAttemptMetricCard("Missed", String.valueOf(missed),
                        TaskStyleUtils.COLOR_DANGER, TaskStyleUtils.TINT_NEUTRAL, false),
                createAttemptMetricCard("Dropped", String.valueOf(dropped),
                        TaskStyleUtils.COLOR_MUTED, TaskStyleUtils.TINT_NEUTRAL, false)
        );
    }

    private VBox createAttemptMetricCard(String title, String value, String textColor,
                                         String backgroundColor, boolean primary) {
        VBox card = new VBox(2);
        card.setAlignment(Pos.CENTER_LEFT);
        card.setMinWidth(primary ? 120 : 78);
        card.setPadding(primary ? new Insets(8, 12, 8, 12) : new Insets(6, 9, 6, 9));
        card.getStyleClass().add("planner-metric-card");
        card.setStyle("-fx-background-color: " + backgroundColor + ";");

        Label valueLabel = new Label(value);
        TaskStyleUtils.fontBold(valueLabel, primary ? 18 : 14);
        TaskStyleUtils.textColor(valueLabel, textColor);

        Label titleLabel = new Label(title);
        TaskStyleUtils.fontNormal(titleLabel, 10);
        TaskStyleUtils.textColor(titleLabel, textColor);

        card.getChildren().addAll(valueLabel, titleLabel);
        return card;
    }

    private List<StudyGoal> getAllAttemptsForDisplayDate() {
        LocalDate today = dateTimeService.getCurrentDate();
        if (displayDate.isAfter(today)) {
            return studyService.getAllGoalsForFutureDate(displayDate);
        }
        return studyService.getAllGoalsForDate(displayDate);
    }

    /**
     * A missed goal as a card: text on top, actions on their own line so their labels never truncate.
     * The day the row advertises is the day it saves to, even if the planner's date changes later.
     */
    private VBox buildTaskRetryRow(StudyGoal goal, RetryDialog dialog) {
        LocalDate target = dialog.target;
        VBox row = new VBox(4);
        row.getStyleClass().add("planner-retry-row");

        Label goalLabel = new Label(goal.getDescription());
        goalLabel.setWrapText(true);
        TaskStyleUtils.fontSemiBold(goalLabel, 13);
        Label attemptLabel = new Label(formatRetryAttemptSummary(goal));
        TaskStyleUtils.fontNormal(attemptLabel, 11);
        TaskStyleUtils.textColor(attemptLabel, TaskStyleUtils.retryTextColor());
        attemptLabel.setWrapText(true);

        Button replanBtn = new Button("Plan retry " + retryDay(target));
        replanBtn.setGraphic(TaskStyleUtils.iconLabel("\u21BA", 12));
        replanBtn.getStyleClass().addAll("btn-orange", "btn-small");
        Button editBtn = editGoalButton(goal);
        editBtn.setOnAction(e -> showEditGoalDialog(goal,
                refreshError -> dialog.showAfterRefresh("Goal saved.", false, refreshError), dialog::reopen));
        MenuButton more = goalActions(goal,
                () -> dialog.refresh("Updated \u201C" + goal.getDescription() + "\u201D.", false));
        FlowPane actions = new FlowPane(6, 6, replanBtn, editBtn, more);
        actions.setPadding(new Insets(4, 0, 0, 0));
        actions.getChildren().forEach(node -> ((Region) node).setMinWidth(Region.USE_PREF_SIZE));
        replanBtn.setOnAction(e -> {
            if (goal.isChecklistComplete()) {
                askCompletedChecklist(goal, dialog, actions, target);
            } else {
                planRetry(goal, dialog, null, target);
            }
        });

        row.getChildren().addAll(goalLabel, attemptLabel, actions);
        return row;
    }

    /**
     * Every checklist line is already ticked, so a retry would start pending with nothing left to do.
     * Ask in the row itself, replacing its actions until the user answers or cancels.
     */
    private void askCompletedChecklist(StudyGoal goal, RetryDialog dialog, FlowPane actions, LocalDate target) {
        List<Node> original = List.copyOf(actions.getChildren());
        Label prompt = mutedLabel("Every checklist item is already ticked.");
        Button startOver = new Button("Start over");
        startOver.getStyleClass().addAll("btn-orange", "btn-small");
        startOver.setOnAction(e -> planRetry(goal, dialog, StudyService.CompletedChecklist.START_OVER, target));
        // Marking done always records today's attempt, so say so when the planner shows another day.
        Button markDone = new Button(isToday(target) ? "Mark done" : "Mark done today");
        markDone.getStyleClass().addAll("btn-success", "btn-small");
        markDone.setOnAction(e -> planRetry(goal, dialog, StudyService.CompletedChecklist.MARK_DONE, target));
        Button cancel = new Button("Cancel");
        cancel.getStyleClass().addAll("btn-gray", "btn-small");
        cancel.setOnAction(e -> actions.getChildren().setAll(original));
        List.of(startOver, markDone, cancel).forEach(button -> button.setMinWidth(Region.USE_PREF_SIZE));
        actions.getChildren().setAll(prompt, startOver, markDone, cancel);
    }

    private boolean isToday(LocalDate date) {
        return date.equals(dateTimeService.getCurrentDate());
    }

    /** "today", or the later day where the planner's retry actions put the new attempt. */
    private String retryDayName(LocalDate target) {
        return isToday(target) ? "today" : target.format(DateTimeFormatter.ofPattern("EEE, MMM d"));
    }

    /** {@link #retryDayName} after a verb: "today" or "for Tue, Nov 10". */
    private String retryDay(LocalDate target) {
        return isToday(target) ? "today" : "for " + retryDayName(target);
    }

    /**
     * Plan the goal's retry for {@code target}, the day its row advertised; {@code choice} answers a
     * complete checklist, else null. A day that has passed since (the row stayed open across
     * midnight) is refused rather than planned on a different day than the one shown.
     */
    private void planRetry(StudyGoal goal, RetryDialog dialog, StudyService.CompletedChecklist choice,
                           LocalDate target) {
        boolean wasToday = isToday(target);
        String day = retryDayName(target);
        String error = null;
        if (target.isBefore(dateTimeService.getCurrentDate())) {
            error = "This retry was for a day that has now passed, so it was not planned. The list has been updated.";
        } else {
            try {
                boolean planned = wasToday
                        ? studyService.replanGoalForToday(goal.getId(), choice)
                        : studyService.planGoalAttempt(goal.getId(), target, choice);
                if (!planned) {
                    error = "This goal is no longer ready to retry. The list has been updated.";
                }
            } catch (Exception ex) {
                error = "Could not plan retry: " + ex.getMessage();
            }
        }
        String name = "“" + goal.getDescription() + "”";
        String done = choice == StudyService.CompletedChecklist.MARK_DONE
                ? "Marked " + name + (wasToday ? " done." : " done today.")
                : choice == StudyService.CompletedChecklist.START_OVER
                ? "Planned " + name + " for " + day + " with its checklist cleared."
                : "Planned " + name + " for " + day + ".";
        dialog.refresh(error != null ? error : done, error != null);
    }

    private String formatRetryAttemptSummary(StudyGoal goal) {
        // Retry rows show the goal's latest attempt, the one that was missed.
        String summary = "Attempt " + goal.getAttemptNumber() + " missed";
        if (goal.getDate() != null) {
            summary += " " + goal.getDate().format(DateTimeFormatter.ofPattern("MMM d"));
        }
        return summary + TaskStyleUtils.criteriaProgress(goal.getCriteria());
    }

    /** Independently collapsible task goals, retaining the user's choice across planner rebuilds. */
    private TitledPane taskGoalGroup(GoalListAgenda.Section section, VBox content) {
        Task task = tasksById.get(section.goals().getFirst().getTaskId());
        String taskId = task == null ? null : task.getId();
        HBox header = goalGroupHeader(section);
        if (task != null && task.getStatus() != TaskStatus.COMPLETED && task.getStatus() != TaskStatus.CANCELLED
                && !displayDate.isBefore(dateTimeService.getCurrentDate())) {
            header.getChildren().add(completeTaskButton(task, section.title()));
        }
        TitledPane pane = new TitledPane(section.title(), content);
        pane.setMinWidth(0);
        pane.getStyleClass().add("planner-task-goals");
        pane.setGraphic(header);
        pane.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        pane.setAccessibleText(header.getAccessibleText());
        pane.setAnimated(false);
        pane.setExpanded(!collapsedGoalTaskIds.contains(taskId));
        pane.expandedProperty().addListener((observable, wasExpanded, expanded) -> {
            if (expanded) {
                collapsedGoalTaskIds.remove(taskId);
            } else {
                collapsedGoalTaskIds.add(taskId);
            }
        });
        return pane;
    }

    private Button completeTaskButton(Task task, String title) {
        Button complete = new Button("Complete task");
        complete.setGraphic(TaskStyleUtils.iconLabel("\u2713", 12));
        complete.getStyleClass().addAll("btn-success", "btn-small");
        complete.setMinWidth(Region.USE_PREF_SIZE);
        complete.setAccessibleText("Complete task " + title);
        complete.setOnAction(event -> startTaskCompletion(task, title));
        return complete;
    }

    private void startTaskCompletion(Task task, String title) {
        taskCompletionFlow.completeTask(task, title, tasksById, this::refreshAfterChange, this::showPlannerError);
    }

    /** A group heading with the task's planned/done summary, or a status's goal count. */
    private HBox goalGroupHeader(GoalListAgenda.Section section) {
        Label title = new Label(section.title());
        title.setWrapText(true);
        title.setMinWidth(0);
        TaskStyleUtils.fontBold(title, 14);
        int total = section.goals().size();
        String count = goalGroup == GoalListAgenda.Group.TASK
                ? total + " planned \u00B7 " + section.goals().stream().filter(StudyGoal::isAchieved).count() + " done"
                : total + (total == 1 ? " goal" : " goals");
        Label countLabel = mutedLabel(count);
        countLabel.setWrapText(false);
        countLabel.setMinWidth(Region.USE_PREF_SIZE);
        HBox header = new HBox(8, title, countLabel);
        header.setMinWidth(0);
        HBox.setHgrow(title, Priority.ALWAYS);
        header.setAccessibleText(section.title() + ", " + count);
        header.setAlignment(Pos.BASELINE_LEFT);
        header.getStyleClass().add("planner-goal-group-header");
        return header;
    }

    /** {@code showTask} names the goal's task under its title; off when a task heading already does. */
    private HBox buildGoalRow(StudyGoal goal, Task linkedTask, boolean showTask) {
        HBox row = new HBox(10);
        row.setAlignment(Pos.TOP_LEFT);
        row.getStyleClass().add("planner-goal-row");

        String bgColor = TaskStyleUtils.TINT_NEUTRAL;
        boolean missed = goal.getAttemptOutcome() == StudyGoal.AttemptOutcome.MISSED
                || goal.isDropped() || goal.isDroppedAttempt();
        if (goal.isAchieved()) {
            bgColor = TaskStyleUtils.TINT_SUCCESS;
        } else if (!missed && goal.isDelayed()) {
            bgColor = goal.getDelayColorIntensity() < 0.5 ? TaskStyleUtils.TINT_WARNING : TaskStyleUtils.TINT_DANGER;
        }
        row.setStyle("-fx-background-color: " + bgColor + ";");
        // StudyService would refuse these: a missed goal waits for a retry, and an earlier day's achievement stays.
        boolean locked = missed || goal.isAchievedBefore(dateTimeService.getCurrentDate());

        CheckBox check = new CheckBox();
        check.setSelected(goal.isAchieved());
        check.setDisable(locked);
        check.setAccessibleText("Achieve goal: " + goal.getDescription());
        check.setOnAction(e -> {
            try {
                studyService.updateStudyGoalAchievement(goal.getId(), check.isSelected(), null);
                appNavigator.notifyDataChanged();
            } catch (Exception ex) {
                showPlannerError("Could not update goal: " + ex.getMessage());
            }
            updateProgress();
            updateTasksDisplay();
        });

        // The goal and its actions share the first line; its task, checklist and attempt sit under it.
        Label title = new Label(goal.getDescription());
        title.setWrapText(true);
        title.setMinWidth(0);
        title.setMaxWidth(Double.MAX_VALUE);
        TaskStyleUtils.fontBold(title, 13);
        if (missed || goal.isAchieved()) {
            TaskStyleUtils.textColor(title, TaskStyleUtils.COLOR_MUTED);
        }
        HBox.setHgrow(title, Priority.ALWAYS);
        HBox actions = new HBox(6, editGoalButton(goal));
        actions.setMinWidth(Region.USE_PREF_SIZE);
        if (!missed && !goal.isAchieved() && displayDate.equals(dateTimeService.getCurrentDate())) {
            Button start = new Button("Start session");
            start.getStyleClass().addAll("btn-success", "btn-small");
            start.setOnAction(event -> startSession(goal));
            start.setDisable(hasActiveSession());
            goalSessionButtons.add(start);
            actions.getChildren().add(start);
        }
        actions.getChildren().add(goalActions(goal));
        HBox titleLine = new HBox(10, title, actions);
        titleLine.setAlignment(Pos.TOP_LEFT);

        VBox textBox = new VBox(4, titleLine);
        textBox.setMinWidth(0);
        if (showTask && linkedTask != null) {
            if (appNavigator != AppNavigator.noOp()) {
                Hyperlink taskLink = new Hyperlink("Task: " + taskTitle(linkedTask));
                taskLink.setWrapText(true);
                taskLink.setMinWidth(0);
                taskLink.setPadding(Insets.EMPTY);
                TaskStyleUtils.fontSemiBold(taskLink, 12);
                taskLink.setOnAction(e -> appNavigator.openTask(linkedTask.getId()));
                textBox.getChildren().add(taskLink);
            } else {
                Label taskLabel = mutedLabel("Task: " + taskTitle(linkedTask));
                taskLabel.setMinWidth(0);
                textBox.getChildren().add(taskLabel);
            }
        }
        if (!goal.getCriteria().isEmpty()) {
            textBox.getChildren().add(TaskStyleUtils.criteriaChecklist(goal.getCriteria(),
                    locked ? null : criterionToggle(goal)));
        }

        Label attemptLabel = new Label(formatAttemptSummary(goal));
        attemptLabel.setWrapText(true);
        TaskStyleUtils.textColor(attemptLabel, missed ? TaskStyleUtils.COLOR_MUTED
                : goal.getMissedAttemptCount() > 0 ? TaskStyleUtils.COLOR_DANGER : TaskStyleUtils.COLOR_MUTED);
        TaskStyleUtils.fontNormal(attemptLabel, 11);
        textBox.getChildren().add(attemptLabel);
        if (goal.isDropped() && goal.getDropReason() != null) {
            textBox.getChildren().add(mutedLabel("Reason: " + goal.getDropReason()));
        }
        HBox.setHgrow(textBox, Priority.ALWAYS);
        row.getChildren().addAll(check, textBox);
        return row;
    }

    private Button editGoalButton(StudyGoal goal) {
        Button editBtn = new Button("Edit");
        editBtn.getStyleClass().addAll("btn-gray", "btn-small");
        editBtn.setOnAction(e -> showEditGoalDialog(goal));
        return editBtn;
    }

    private MenuButton goalActions(StudyGoal goal) {
        return goalActions(goal, null);
    }

    /** {@code afterChange} replaces the default close-and-refresh; it must refresh the planner itself. */
    private MenuButton goalActions(StudyGoal goal, Runnable afterChange) {
        return GoalActions.menu(goal, studyService, dateTimeService.getCurrentDate(), afterChange != null
                ? afterChange : () -> {
                    if (modalManager == null) {
                        closeModal.run();
                    }
                    appNavigator.notifyDataChanged();
                    updateTasksDisplay();
                    updateProgress();
                }, modalManager);
    }

    private void showEditGoalDialog(StudyGoal goal) {
        showEditGoalDialog(goal, refreshError -> closeModal.run(), closeModal);
    }

    /**
     * Edit an existing goal's description, done-when checklist and (while pending) its date.
     * {@code onSaved} receives the refresh error, or null on success, after the save succeeds.
     */
    private void showEditGoalDialog(StudyGoal goal, Consumer<String> onSaved, Runnable onCancel) {
        VBox content = new VBox(12);
        content.setPadding(new Insets(20));
        content.getStyleClass().add("modal-content");
        content.setMaxWidth(450);
        content.setMaxHeight(Region.USE_PREF_SIZE);

        Label headerLabel = new Label("Edit goal");
        TaskStyleUtils.fontBold(headerLabel, 16);
        StudyGoal currentGoal = StudyGoal.findById(goal.getId()).orElse(goal);
        GoalEditFields fields = new GoalEditFields(currentGoal, displayDate, dateTimeService.getCurrentDate());

        Button saveBtn = new Button("Save");
        saveBtn.getStyleClass().add("btn-primary");
        saveBtn.setOnAction(e -> {
            try {
                fields.save(studyService, currentGoal);
            } catch (Exception ex) {
                fields.showError(ex.getMessage());
                return;
            }
            onSaved.accept(refreshAfterChange());
        });
        Button cancelBtn = new Button("Cancel");
        cancelBtn.getStyleClass().add("btn-cancel");
        cancelBtn.setOnAction(e -> onCancel.run());
        HBox btnRow = new HBox(10, cancelBtn, saveBtn);
        btnRow.setAlignment(Pos.CENTER_RIGHT);

        content.getChildren().addAll(headerLabel, fields.view(), btnRow);
        ScrollPane wrapper = new ScrollPane(content);
        wrapper.setFitToWidth(true);
        wrapper.getStyleClass().add("transparent-bg");
        wrapper.setMaxWidth(470);
        wrapper.setMaxHeight(600);
        if (modalManager != null) {
            modalManager.show(wrapper, null, onCancel, false);
        } else {
            showModal.accept(wrapper);
        }
    }

    private String formatAttemptSummary(StudyGoal goal) {
        String summary = "Attempt " + goal.getAttemptNumber();
        if (goal.isAchieved()) {
            summary += " - achieved";
        } else if (goal.getAttemptOutcome() == StudyGoal.AttemptOutcome.MISSED) {
            summary += " - missed";
        } else if (goal.isDroppedAttempt()) {
            summary += " - dropped";
        } else {
            summary += " - pending";
        }
        if (goal.isDropped() && !goal.isDroppedAttempt()) {
            summary += " · goal dropped";
        }
        return summary + TaskStyleUtils.criteriaProgress(goal.getCriteria());
    }

    private BiConsumer<Integer, Boolean> criterionToggle(StudyGoal goal) {
        return (index, ticked) -> {
            try {
                studyService.setGoalCriterionDone(goal.getId(), index, ticked);
                appNavigator.notifyDataChanged();
            } catch (Exception ex) {
                showPlannerError("Could not update checklist: " + ex.getMessage());
            }
            updateProgress();
            updateTasksDisplay();
        };
    }

    // ──────────────────────────────────────────────
    // SESSION DISPLAY (FlowPane)
    // ──────────────────────────────────────────────

    private void updateSessionsDisplay() {
        sessionsTitle.setText(displayDate.equals(dateTimeService.getCurrentDate())
                ? "Today's Sessions" : "Sessions · " + displayDate.format(DateTimeFormatter.ofPattern("MMM d")));
        sessionsFlowPane.getChildren().clear();
        List<StudySession> sessions = studyService.getSessionsForDate(displayDate);
        List<StudySession> completedSessions = sessions.stream()
                .filter(StudySession::isCompleted)
                .toList();
        List<StudySession> incompleteSessions = sessions.stream()
                .filter(session -> !session.isCompleted())
                .toList();

        for (StudySession session : completedSessions) {
            sessionsFlowPane.getChildren().add(buildSessionCard(session));
        }

        for (StudySession session : incompleteSessions) {
            sessionsFlowPane.getChildren().add(buildIncompleteSessionCard(session));
        }

        if (sessionsFlowPane.getChildren().isEmpty()) {
            Label none = new Label("No sessions for this date.");
            TaskStyleUtils.fontNormal(none, 13);
            TaskStyleUtils.textColor(none, TaskStyleUtils.COLOR_MUTED);
            sessionsFlowPane.getChildren().add(none);
        }
    }

    /** Compact session card for the FlowPane. */
    private VBox buildSessionCard(StudySession session) {
        VBox card = new VBox(5);
        card.setPadding(new Insets(10, 12, 10, 12));
        card.setPrefWidth(200);
        card.getStyleClass().add("session-card");

        String startStr = session.getStartTime() != null
                ? session.getStartTime().format(DateTimeFormatter.ofPattern("HH:mm")) : "?";
        String endStr = session.getEndTime() != null
                ? session.getEndTime().format(DateTimeFormatter.ofPattern("HH:mm")) : "?";

        Label timeLabel = new Label(startStr + "\u2013" + endStr);
        timeLabel.setGraphic(TaskStyleUtils.iconLabel("\u23F0", 12));
        TaskStyleUtils.fontBold(timeLabel, 12);

        Label durationLabel = new Label(session.getDurationMinutes() + " min");
        TaskStyleUtils.fontNormal(durationLabel, 11);
        TaskStyleUtils.textColor(durationLabel, TaskStyleUtils.COLOR_MUTED);

        // Focus stars (compact)
        StringBuilder stars = new StringBuilder();
        for (int i = 1; i <= 5; i++) stars.append(i <= session.getFocusLevel() ? "\u2605" : "\u2606");
        Label focusLabel = new Label(stars.toString());
        TaskStyleUtils.fontEmoji(focusLabel, 12);
        TaskStyleUtils.textColor(focusLabel, TaskStyleUtils.COLOR_WARNING);

        Label pointsLabel = new Label(session.getPointsEarned() + " pts");
        pointsLabel.setGraphic(TaskStyleUtils.iconLabel("\u2666", 11));
        TaskStyleUtils.fontSemiBold(pointsLabel, 11);
        TaskStyleUtils.textColor(pointsLabel, TaskStyleUtils.COLOR_SUCCESS);

        // Action buttons row
        HBox btnRow = new HBox(5);
        btnRow.setAlignment(Pos.CENTER_RIGHT);

        Button detailsBtn = new Button("Details");
        detailsBtn.getStyleClass().addAll("btn-primary", "btn-small", "btn-compact");
        detailsBtn.setOnAction(e -> showSessionDetails(session));

        Button deleteBtn = new Button("\u2715");
        deleteBtn.setAccessibleText("Delete session");
        TaskStyleUtils.fontEmoji(deleteBtn, 11);
        deleteBtn.getStyleClass().addAll("btn-danger", "btn-small", "btn-compact");
        deleteBtn.setOnAction(e -> {
            if (modalManager != null) {
                modalManager.confirm(
                        "Delete Session",
                        "Delete this study session?",
                        "Delete",
                        "btn-danger",
                        () -> {
                            studyService.deleteStudySession(session.getId());
                            appNavigator.notifyDataChanged();
                            if (toastHost != null) {
                                toastHost.success("Session deleted.");
                            }
                            updateSessionsDisplay();
                        });
                return;
            }
            Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                    "Delete this session?", ButtonType.OK, ButtonType.CANCEL);
            alert.setHeaderText(null);
            alert.initOwner(this.getScene() != null ? this.getScene().getWindow() : null);
            alert.showAndWait().ifPresent(bt -> {
                if (bt == ButtonType.OK) {
                    studyService.deleteStudySession(session.getId());
                    appNavigator.notifyDataChanged();
                    updateSessionsDisplay();
                }
            });
        });

        btnRow.getChildren().addAll(detailsBtn, deleteBtn);
        card.getChildren().addAll(timeLabel, durationLabel, focusLabel, pointsLabel, btnRow);
        Label linkLabel = TaskStyleUtils.sessionLinkLabel(session, displayDateGoalsById, tasksById);
        if (linkLabel != null) {
            card.getChildren().add(card.getChildren().size() - 1, linkLabel);
        }
        return card;
    }

    /** Renders a goal or task entry in the session link ComboBox. */
    private ListCell<Object> sessionLinkCell() {
        return new ListCell<>() {
            @Override
            protected void updateItem(Object item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty ? null : sessionLinkText(item));
            }
        };
    }

    private String sessionLinkText(Object item) {
        String text;
        if (item instanceof StudyGoal goal) {
            text = "Goal: " + goal.getDescription();
        } else if (item instanceof Task task) {
            text = "Task: " + taskTitle(task);
        } else {
            return "None";
        }
        return text.length() > 60 ? text.substring(0, 57) + "\u2026" : text;
    }

    /** Fills the link ComboBox with today's pending goals, then tasks from today's plan not already covered by one. */
    private void populateSessionLinkCombo(ComboBox<Object> combo) {
        Object selected = combo.getValue();
        combo.getItems().clear();
        combo.getItems().add(null);
        LocalDate today = dateTimeService.getCurrentDate();
        List<StudyGoal> todayAttempts = studyService.getAllGoalsForDate(today);
        List<StudyGoal> goals = todayAttempts.stream()
                .filter(goal -> !goal.isDropped() && !goal.isDroppedAttempt()
                        && goal.getAttemptOutcome() == StudyGoal.AttemptOutcome.PENDING)
                .toList();
        combo.getItems().addAll(goals);
        Set<String> linkedTaskIds = goals.stream()
                .map(StudyGoal::getTaskId)
                .filter(id -> id != null && !id.isBlank())
                .collect(java.util.stream.Collectors.toSet());
        List<Task> allTasks = taskService.getTasks();
        tasksById = new LinkedHashMap<>();
        allTasks.forEach(task -> tasksById.putIfAbsent(task.getId(), task));
        PlannerAgenda.build(today, today, allTasks, todayAttempts,
                        StudyGoal.findDelayedAndNotReplanned(),
                        taskService.getMissedRecurringOccurrences(today),
                        taskService::isRecurringOccurrence)
                .entries().stream()
                .map(PlannerAgenda.Entry::task)
                .filter(task -> task != null && !linkedTaskIds.contains(task.getId()))
                .forEach(combo.getItems()::add);
        // Re-select by id: StudyGoal has no equals(), and the previously
        // selected instance is never in the freshly loaded list.
        combo.setValue(combo.getItems().stream()
                .filter(item -> sameLinkTarget(item, selected))
                .findFirst().orElse(null));
    }

    private static boolean sameLinkTarget(Object item, Object selected) {
        if (item instanceof StudyGoal goal && selected instanceof StudyGoal prev) {
            return goal.getId().equals(prev.getId());
        }
        if (item instanceof Task task && selected instanceof Task prev) {
            return task.getId().equals(prev.getId());
        }
        return false;
    }

    private VBox buildIncompleteSessionCard(StudySession session) {
        VBox card = new VBox(5);
        card.setPadding(new Insets(10, 12, 10, 12));
        card.setPrefWidth(220);
        card.getStyleClass().add("session-card-incomplete");

        String startStr = session.getStartTime() != null
                ? session.getStartTime().format(DateTimeFormatter.ofPattern("HH:mm")) : "?";
        String endStr = session.getEndTime() != null
                ? session.getEndTime().format(DateTimeFormatter.ofPattern("HH:mm")) : "?";

        Label statusLabel = new Label(session.isActive() ? "Active, not completed" : "Incomplete session");
        statusLabel.setGraphic(TaskStyleUtils.iconLabel(session.isActive() ? "\u23F3" : "\u26A0", 11));
        TaskStyleUtils.fontBold(statusLabel, 11);
        TaskStyleUtils.textColor(statusLabel, TaskStyleUtils.COLOR_ORANGE);

        Label timeLabel = new Label(startStr + "\u2013" + endStr);
        timeLabel.setGraphic(TaskStyleUtils.iconLabel("\u23F0", 12));
        TaskStyleUtils.fontBold(timeLabel, 12);

        String durationText = session.getDurationMinutes() > 0
                ? session.getDurationMinutes() + " min tracked"
                : "Not completed";
        Label durationLabel = new Label(durationText);
        TaskStyleUtils.fontNormal(durationLabel, 11);
        TaskStyleUtils.textColor(durationLabel, TaskStyleUtils.COLOR_MUTED);

        Button detailsBtn = new Button("Details");
        detailsBtn.getStyleClass().addAll("btn-primary", "btn-small", "btn-compact");
        detailsBtn.setOnAction(e -> showSessionDetails(session));

        Button deleteBtn = new Button("\u2715");
        deleteBtn.setAccessibleText("Delete incomplete session");
        TaskStyleUtils.fontEmoji(deleteBtn, 11);
        deleteBtn.getStyleClass().addAll("btn-danger", "btn-small", "btn-compact");
        deleteBtn.setOnAction(e -> {
            Runnable performDelete = () -> {
                studyService.deleteStudySession(session.getId());
                appNavigator.notifyDataChanged();
                if (currentSession != null && currentSession.getId().equals(session.getId())) {
                    sessionNotesAutosave.stop();
                    currentSession = null;
                    stopSessionTimer();
                    setSessionNotesText("");
                    syncSessionControls();
                    notifySessionStateChanged();
                }
                if (toastHost != null) {
                    toastHost.success("Incomplete session deleted.");
                }
                updateSessionsDisplay();
            };
            if (modalManager != null) {
                modalManager.confirm(
                        "Delete Incomplete Session",
                        "Delete this incomplete session?",
                        "Delete",
                        "btn-danger",
                        performDelete);
                return;
            }
            Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                    "Delete this incomplete session?", ButtonType.OK, ButtonType.CANCEL);
            alert.setHeaderText(null);
            alert.initOwner(this.getScene() != null ? this.getScene().getWindow() : null);
            alert.showAndWait().ifPresent(bt -> {
                if (bt == ButtonType.OK) {
                    performDelete.run();
                }
            });
        });

        HBox btnRow = new HBox(5, detailsBtn, deleteBtn);
        btnRow.setAlignment(Pos.CENTER_RIGHT);

        card.getChildren().addAll(statusLabel, timeLabel, durationLabel, btnRow);
        Label linkLabel = TaskStyleUtils.sessionLinkLabel(session, displayDateGoalsById, tasksById);
        if (linkLabel != null) {
            card.getChildren().add(card.getChildren().size() - 1, linkLabel);
        }
        return card;
    }

    // ──────────────────────────────────────────────
    // DIALOGS
    // ──────────────────────────────────────────────

    private void showAddGoalDialog(Task linkedTask) {
        showAddGoalDialog(linkedTask, refreshError -> closeModal.run(), closeModal);
    }

    /** {@code onAdded} receives the refresh error, or null on success, after the save succeeds. */
    private void showAddGoalDialog(Task linkedTask, Consumer<String> onAdded, Runnable onCancel) {
        VBox content = new VBox(12);
        content.setPadding(new Insets(20));
        content.getStyleClass().add("modal-content");
        content.setMaxWidth(450);
        content.setMaxHeight(Region.USE_PREF_SIZE);

        Label headerLabel = new Label(linkedTask != null
                ? "Add goal for: " + taskTitle(linkedTask)
                : "Create a new study goal");
        TaskStyleUtils.fontBold(headerLabel, 16);

        // Date — default to max(displayDate, today) so adding from a past date never pre-fills an invalid past date.
        LocalDate currentToday = dateTimeService.getCurrentDate();
        LocalDate defaultDate = displayDate.isBefore(currentToday) ? currentToday : displayDate;
        DatePicker datePicker = new DatePicker(defaultDate);
        datePicker.setDayCellFactory(picker -> new DateCell() {
            @Override
            public void updateItem(LocalDate item, boolean empty) {
                super.updateItem(item, empty);
                boolean disabled = empty || item == null || item.isBefore(dateTimeService.getCurrentDate());
                setDisable(disabled);
                getStyleClass().remove("date-cell-disabled");
                if (disabled && !empty && item != null) {
                    getStyleClass().add("date-cell-disabled");
                }
            }
        });

        HBox dateRow = new HBox(8, new Label("Date:"), datePicker);
        dateRow.setAlignment(Pos.CENTER_LEFT);

        TextArea descArea = new TextArea();
        descArea.setPromptText("Goal description...");
        descArea.setPrefRowCount(3);
        descArea.setWrapText(true);

        TextArea criteriaArea = TaskStyleUtils.criteriaArea(null);
        Label criteriaLabel = new Label(TaskStyleUtils.CRITERIA_LABEL);

        // The goal's task: any active task when none is pre-linked; otherwise the linked task,
        // or one of its active subtasks, so a parent's planning tile can plan a subtask's work.
        ComboBox<Task> taskCombo = new ComboBox<>();
        taskCombo.setMaxWidth(Double.MAX_VALUE);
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
        if (linkedTask == null) {
            Label taskLabel = new Label("Link to task (optional):");
            TaskStyleUtils.fontBold(taskLabel, 12);
            taskCombo.setPromptText("None");
            taskCombo.getItems().add(null);
            taskCombo.getItems().addAll(taskService.getActiveTasks());
            content.getChildren().addAll(headerLabel, dateRow, new Label("Description:"), descArea,
                    criteriaLabel, criteriaArea, new VBox(4, taskLabel, taskCombo));
        } else {
            List<Task> subtasks = tasksById.values().stream()
                    .filter(task -> linkedTask.getId().equals(task.getParentId())
                            && CalendarAgenda.isActive(task.getStatus()))
                    .sorted(TaskListAgenda.TASK_ORDER).toList();
            taskCombo.getItems().add(linkedTask);
            taskCombo.getItems().addAll(subtasks);
            taskCombo.setValue(linkedTask);
            content.getChildren().add(headerLabel);
            if (!subtasks.isEmpty()) {
                taskCombo.setAccessibleText("Plan this goal for");
                taskCombo.valueProperty().addListener((obs, old, task) ->
                        headerLabel.setText("Add goal for: " + taskTitle(task)));
                HBox forRow = new HBox(8, new Label("For:"), taskCombo);
                forRow.setAlignment(Pos.CENTER_LEFT);
                HBox.setHgrow(taskCombo, Priority.ALWAYS);
                content.getChildren().add(forRow);
            }
            content.getChildren().addAll(dateRow,
                    new Label("Description:"), descArea, criteriaLabel, criteriaArea);
        }

        Button okBtn = new Button("Add Goal");
        okBtn.getStyleClass().add("btn-purple");
        okBtn.setDisable(true);
        descArea.textProperty().addListener((obs, o, n) -> okBtn.setDisable(n.trim().isEmpty()));

        Button cancelBtn = new Button("Cancel");
        cancelBtn.getStyleClass().add("btn-cancel");
        cancelBtn.setOnAction(e -> onCancel.run());

        Label errorLabel = new Label();
        errorLabel.setWrapText(true);
        errorLabel.setGraphic(TaskStyleUtils.iconLabel("\u26A0", 12));
        TaskStyleUtils.textColor(errorLabel, TaskStyleUtils.COLOR_DANGER);
        errorLabel.setVisible(false);
        errorLabel.setManaged(false);

        okBtn.setOnAction(e -> {
            String desc = descArea.getText().trim();
            if (desc.isEmpty()) return;
            try {
                TaskStyleUtils.commitDatePicker(datePicker);
                LocalDate date = datePicker.getValue() != null ? datePicker.getValue() : defaultDate;
                String taskId = taskCombo.getValue() != null ? taskCombo.getValue().getId() : null;
                studyService.addStudyGoal(desc, date, taskId, criteriaArea.getText());
            } catch (Exception ex) {
                errorLabel.setText(ex.getMessage() != null ? ex.getMessage() : "Could not add goal.");
                errorLabel.setVisible(true);
                errorLabel.setManaged(true);
                return;
            }
            onAdded.accept(refreshAfterChange());
        });

        HBox btnRow = new HBox(10, cancelBtn, okBtn);
        btnRow.setAlignment(Pos.CENTER_RIGHT);
        content.getChildren().addAll(errorLabel, btnRow);

        ScrollPane wrapper = new ScrollPane(content);
        wrapper.setFitToWidth(true);
        wrapper.getStyleClass().add("transparent-bg");
        wrapper.setMaxWidth(470);
        wrapper.setMaxHeight(600);
        if (modalManager != null) {
            modalManager.show(wrapper, descArea, onCancel, false);
        } else {
            showModal.accept(wrapper);
        }
    }

    /**
     * Opens the End Session modal for the active session, shared by the planner's Stop button,
     * the main header active-session pill, and the 3-way app-close prompt.
     */
    public void openEndSessionModal(Runnable onEnded, Runnable onCancelled) {
        restoreActiveSessionIfNeeded();
        if (currentSession == null || !currentSession.isActive()) {
            if (onCancelled != null) {
                onCancelled.run();
            }
            return;
        }
        currentSession.setSessionText(sessionTextArea.getText());
        showEndSessionDialog(onEnded, onCancelled);
    }

    private void showEndSessionDialog(Runnable onEnded, Runnable onCancelled) {
        VBox content = new VBox(15);
        content.setPadding(new Insets(20));
        content.getStyleClass().add("modal-content");
        content.setMaxWidth(400);
        content.setMaxHeight(Region.USE_PREF_SIZE);

        Label headerLabel = new Label("How was your study session?");
        TaskStyleUtils.fontBold(headerLabel, 16);

        Label focusLabel = new Label("Focus Level (1–5):");
        Slider focusSlider = new Slider(1, 5, 3);
        focusSlider.setShowTickLabels(true);
        focusSlider.setShowTickMarks(true);
        focusSlider.setMajorTickUnit(1);
        focusSlider.setMinorTickCount(0);
        focusSlider.setSnapToTicks(true);

        Label focusWarning = new Label("Average focus.");
        TaskStyleUtils.fontNormal(focusWarning, 11);
        focusWarning.setWrapText(true);
        TaskStyleUtils.textColor(focusWarning, TaskStyleUtils.COLOR_WARNING);

        focusSlider.valueProperty().addListener((obs, o, nv) -> {
            int lv = (int) Math.round(nv.doubleValue());
            if (lv <= 2) {
                focusWarning.setText("Low focus \u2014 this session scores less per minute.");
                focusWarning.setGraphic(TaskStyleUtils.iconLabel("\u26A0", 11));
                TaskStyleUtils.textColor(focusWarning, TaskStyleUtils.COLOR_DANGER);
            } else if (lv == 3) {
                focusWarning.setText("Average focus.");
                focusWarning.setGraphic(null);
                TaskStyleUtils.textColor(focusWarning, TaskStyleUtils.COLOR_WARNING);
            } else {
                focusWarning.setText("Great focus \u2014 this session scores more per minute.");
                focusWarning.setGraphic(TaskStyleUtils.iconLabel("\u2713", 11));
                TaskStyleUtils.textColor(focusWarning, TaskStyleUtils.COLOR_SUCCESS);
            }
        });

        TextArea notesArea = new TextArea();
        notesArea.setPromptText("What did you accomplish?");
        notesArea.setPrefRowCount(3);

        Label errorLabel = new Label();
        errorLabel.setGraphic(TaskStyleUtils.iconLabel("\u26A0", 12));
        TaskStyleUtils.textColor(errorLabel, TaskStyleUtils.COLOR_DANGER);
        errorLabel.setWrapText(true);
        errorLabel.setVisible(false);
        errorLabel.setManaged(false);

        Runnable cancelAction = () -> {
            closeModal.run();
            syncSessionControls();
            if (onCancelled != null) {
                onCancelled.run();
            }
        };

        Button okBtn = new Button("OK");
        okBtn.getStyleClass().add("btn-primary");
        Button cancelBtn = new Button("Cancel");
        cancelBtn.getStyleClass().add("btn-cancel");
        cancelBtn.setOnAction(e -> cancelAction.run());

        okBtn.setOnAction(e -> {
            try {
                sessionNotesAutosave.stop();
                currentSession.setSessionText(sessionTextArea.getText());
                StudySessionEnd sessionEnd = new StudySessionEnd(
                        (int) Math.round(focusSlider.getValue()), notesArea.getText());
                studyService.endStudySession(currentSession, sessionEnd);
                stopSessionTimer();
                currentSession = null;
                setSessionNotesText("");
                syncSessionControls();
                closeModal.run();
                updateSessionsDisplay();
                updateProgress();
                appNavigator.notifyDataChanged();
                notifySessionStateChanged();
                if (toastHost != null) {
                    toastHost.success("Study session completed.");
                }
                if (onEnded != null) {
                    onEnded.run();
                }
            } catch (Exception ex) {
                errorLabel.setText("Failed to save session: " + ex.getMessage());
                errorLabel.setVisible(true);
                errorLabel.setManaged(true);
            }
        });

        HBox btnRow = new HBox(10, cancelBtn, okBtn);
        btnRow.setAlignment(Pos.CENTER_RIGHT);

        content.getChildren().addAll(headerLabel, focusLabel, focusSlider, focusWarning,
                new Label("Notes:"), notesArea, errorLabel, btnRow);
        if (modalManager != null) {
            modalManager.show(content, focusSlider, cancelAction, false);
        } else {
            showModal.accept(content);
        }
    }

    /** Opens the shared compact Session Details modal showing live notes and end-of-session summary. */
    private void showSessionDetails(StudySession session) {
        SessionDetailsModal.show(session, displayDateGoalsById, tasksById,
                appNavigator, modalManager, showModal, closeModal);
    }

    // ──────────────────────────────────────────────
    // TIMER / PROGRESS
    // ──────────────────────────────────────────────

    private void updateProgress() {
        int progress;
        String suffix = "";
        if (displayDate.equals(dateTimeService.getCurrentDate())) {
            progress = studyService.calculateDailyProgress();
        } else {
            List<StudyGoal> active = displayDateAttempts.stream()
                    .filter(goal -> !goal.isDroppedAttempt())
                    .toList();
            if (active.isEmpty()) {
                progress = 0;
                suffix = " (no goals planned)";
            } else {
                long achieved = active.stream().filter(StudyGoal::isAchieved).count();
                progress = (int) Math.round((double) achieved / active.size() * 100);
            }
        }
        dailyProgressBar.setProgress(progress / 100.0);
        progressLabel.setText("Daily Progress: " + progress + "%" + suffix);
    }

    private void startSessionTimer() {
        if (sessionTimer != null) sessionTimer.stop();
        sessionTimer = new Timeline(new KeyFrame(Duration.seconds(1),
                e -> updateSessionTimer()));
        sessionTimer.setCycleCount(Timeline.INDEFINITE);
        sessionTimer.play();
        updateSessionTimer();
    }

    private void stopSessionTimer() {
        if (sessionTimer != null) {
            sessionTimer.stop();
            sessionTimer = null;
        }
    }

    private void updateSessionTimer() {
        if (sessionStatusLabel == null) {
            return;
        }
        boolean active = currentSession != null && currentSession.isActive();
        String text;
        if (active) {
            currentSession.updateRealTimeProgress();
            int elapsed = currentSession.getCurrentElapsedMinutes();
            int h = elapsed / 60, m = elapsed % 60;
            text = h > 0
                    ? String.format("⌚ Session running: %dh %02dm", h, m)
                    : String.format("⌚ Session running: %dm", m);
        } else {
            text = "No active session";
        }
        if (!text.equals(lastSessionTimerText)) {
            sessionStatusLabel.setText(text);
            lastSessionTimerText = text;
        }
        if (!Boolean.valueOf(active).equals(lastSessionTimerActive)) {
            TaskStyleUtils.textColor(sessionStatusLabel, active ? TaskStyleUtils.COLOR_SUCCESS : null);
            lastSessionTimerActive = active;
        }
    }

    public boolean hasActiveSession() {
        return currentSession != null && currentSession.isActive();
    }

    public void focusLiveSessionNotes() {
        restoreActiveSessionIfNeeded();
        if (liveNotesPane != null) {
            liveNotesPane.setExpanded(true);
        }
        if (sessionTextArea != null && !sessionTextArea.isDisabled()) {
            sessionTextArea.requestFocus();
        }
    }

    private void setSessionNotesText(String text) {
        String normalized = text == null ? "" : text;
        savedSessionText = normalized;
        populatingSessionNotes = true;
        try {
            if (sessionTextArea != null) {
                sessionTextArea.setText(normalized);
            }
        } finally {
            populatingSessionNotes = false;
        }
    }

    public boolean flushLiveSessionNotes() {
        sessionNotesAutosave.stop();
        if (!hasActiveSession() || sessionTextArea == null) {
            return true;
        }
        String current = sessionTextArea.getText() == null ? "" : sessionTextArea.getText();
        if (current.equals(savedSessionText)) {
            return true;
        }
        try {
            studyService.saveActiveSessionText(currentSession, current);
            savedSessionText = current;
            return true;
        } catch (Exception ex) {
            showPlannerError("Could not save live session notes: " + ex.getMessage());
            return false;
        }
    }

    /** Stops active-session timer and autosave debounce cleanly before application exit. */
    public void stopBackgroundTimers() {
        stopSessionTimer();
        sessionNotesAutosave.stop();
    }

    /** Resets active-session UI if another tab (such as Calendar) deleted the running session. */
    public void onExternalSessionDeleted(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        if (currentSession != null && sessionId.equals(currentSession.getId())) {
            sessionNotesAutosave.stop();
            currentSession = null;
            stopSessionTimer();
            setSessionNotesText("");
            syncSessionControls();
            notifySessionStateChanged();
        }
        if (sessionsFlowPane != null) {
            updateSessionsDisplay();
        }
    }

    private void notifySessionStateChanged() {
        if (onSessionStateChanged != null) {
            onSessionStateChanged.run();
        }
    }

    private void syncSessionControls() {
        if (startSessionBtn == null || endSessionBtn == null || sessionStatusLabel == null || sessionTextArea == null) {
            return;
        }

        boolean hasActiveSession = hasActiveSession();
        startSessionBtn.setDisable(hasActiveSession);
        startSessionBtn.setVisible(!hasActiveSession);
        startSessionBtn.setManaged(!hasActiveSession);
        endSessionBtn.setDisable(!hasActiveSession);
        endSessionBtn.setVisible(hasActiveSession);
        endSessionBtn.setManaged(hasActiveSession);
        sessionLinkCombo.setVisible(!hasActiveSession);
        sessionLinkCombo.setManaged(!hasActiveSession);
        sessionTextArea.setDisable(!hasActiveSession);
        goalSessionButtons.forEach(button -> button.setDisable(hasActiveSession));
        sessionLinkLabel.setVisible(hasActiveSession);
        sessionLinkLabel.setManaged(hasActiveSession);
        if (hasActiveSession) {
            String goalId = currentSession.getGoalId();
            String goal = null;
            if (goalId != null) {
                StudyGoal cached = displayDateGoalsById.get(goalId);
                goal = cached != null ? cached.getDescription()
                        : StudyGoal.findById(goalId).map(StudyGoal::getDescription).orElse(null);
            }
            String taskId = currentSession.getTaskId();
            String task = null;
            if (taskId != null) {
                Task cachedTask = tasksById.get(taskId);
                task = cachedTask != null ? taskTitle(cachedTask)
                        : Task.findById(taskId).map(this::taskTitle).orElse(null);
            }
            String link = task != null && goal != null ? task + " · " + goal
                    : task != null ? task : goal != null ? goal : "Unlinked session";
            sessionLinkLabel.setText(link.replaceAll("\\s+", " "));
            sessionLinkLabel.setTooltip(new Tooltip(link));
        }

        if (!hasActiveSession) {
            updateSessionTimer();
        }
    }

    private void restoreActiveSessionIfNeeded() {
        if (currentSession != null || sessionTextArea == null) {
            return;
        }
        StudySession activeSession = studyService.getActiveSession().orElse(null);
        if (activeSession == null) {
            return;
        }

        currentSession = activeSession;
        setSessionNotesText(activeSession.getSessionText());
        startSessionTimer();
        notifySessionStateChanged();
    }

    /** Deep-link entry point from {@link AppNavigator}: switches planner to {@code date}. */
    public void openDate(LocalDate date) {
        if (date != null) {
            navigateToDate(date);
        }
    }

    private void navigateToDate(LocalDate targetDate) {
        if (!reflectionEditor.flush()) {
            return;
        }
        displayDate = targetDate;
        updateDisplay();
    }

    // ──────────────────────────────────────────────
    // DATE CHANGE LISTENER
    // ──────────────────────────────────────────────

    private void onDateChanged(LocalDate newDate) {
        // When the real date rolls over at midnight, flush any pending reflection before snapping to today.
        if (!reflectionEditor.flush()) {
            return;
        }
        displayDate = newDate;
        updateDisplay();
    }

    // ──────────────────────────────────────────────
    // RefreshablePanel
    // ──────────────────────────────────────────────

    @Override
    public void updateDisplay() {
        plannerError.setVisible(false);
        plannerError.setManaged(false);
        restoreActiveSessionIfNeeded();
        boolean isToday = displayDate.equals(dateTimeService.getCurrentDate());
        String prefix = isToday ? "Today \u2014 " : "";
        dateNavLabel.setGraphic(dateNavIcon);
        dateNavLabel.setText(prefix + displayDate.format(
                DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy")));

        updateTasksDisplay();
        updateSessionsDisplay();
        updateProgress();

        if (!displayDate.equals(reflectionEditor.getOpenDate()) || !reflectionEditor.isDirty()) {
            DailyReflection todayReflection = studyService.getDailyReflectionForDate(displayDate).orElse(null);
            reflectionEditor.loadContent(displayDate,
                    todayReflection != null ? todayReflection.getReflectionText() : "");
        }
    }

    @Override
    public boolean flushPendingChanges() {
        boolean notesSaved = flushLiveSessionNotes();
        boolean reflectionSaved = reflectionEditor.flush();
        return notesSaved && reflectionSaved;
    }

    @Override
    public void onNewAction() {
        showAddGoalDialog(null);
    }

    @Override
    public void saveLayoutPreferences() {
        if (uiPreferences != null && mainSplitPane != null && !mainSplitPane.getDividers().isEmpty()) {
            double pos = mainSplitPane.getDividers().getFirst().getPosition();
            if (Double.isFinite(pos) && pos > 0.05 && pos < 0.95) {
                uiPreferences.setDividerPosition(UiPreferences.DIVIDER_PLANNER, pos);
            }
        }
    }

    @Override
    public Node getView() {
        return this;
    }

    private String taskTitle(Task task) {
        return CalendarAgenda.taskTitle(task, tasksById);
    }

}
