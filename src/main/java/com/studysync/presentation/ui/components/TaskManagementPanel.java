package com.studysync.presentation.ui.components;

import com.studysync.domain.entity.StudyGoal;
import com.studysync.domain.entity.Task;
import com.studysync.domain.entity.TaskLink;
import com.studysync.domain.entity.TaskReschedule;
import com.studysync.domain.valueobject.TaskCategory;
import com.studysync.domain.valueobject.TaskPriority;
import com.studysync.domain.valueobject.TaskStatus;
import com.studysync.domain.service.TaskService;
import com.studysync.domain.service.CategoryService;
import com.studysync.domain.service.DateTimeService;
import com.studysync.domain.service.StudyService;
import com.studysync.domain.service.TaskUpdate;
import com.studysync.presentation.ui.AppNavigator;
import com.studysync.presentation.ui.ModalManager;
import com.studysync.presentation.ui.ToastHost;
import com.studysync.presentation.ui.UiPreferences;
import javafx.animation.PauseTransition;
import javafx.application.HostServices;
import javafx.css.PseudoClass;
import javafx.geometry.Bounds;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.*;
import javafx.util.Duration;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Urgency-grouped task families with a persistent selection and detail sidebar.
 * Create/edit forms open in the app modal overlay.
 */
public class TaskManagementPanel extends BorderPane implements RefreshablePanel {

    private static final PseudoClass SELECTED = PseudoClass.getPseudoClass("selected");

    private enum QuickFilter {
        ALL("All"),
        ACTIVE("Active"),
        OVERDUE("Overdue"),
        RECURRING("Recurring");

        final String label;

        QuickFilter(String label) {
            this.label = label;
        }
    }

    private final TaskService taskService;
    private final CategoryService categoryService;
    private final StudyService studyService;
    private final DateTimeService dateTimeService;
    private final Consumer<Node> showModal;
    private final Runnable closeModal;
    private final HostServices hostServices;
    private final ModalManager modalManager;
    private final ToastHost toastHost;
    private final UiPreferences uiPreferences;
    private final AppNavigator appNavigator;
    private final TaskCompletionFlow taskCompletionFlow;
    private final MarkdownView detailsNotesView;

    private final VBox taskList = new VBox(12);
    private final VBox taskDetails = new VBox(12);
    private final ScrollPane listScroll;
    private final ScrollPane detailScroll;
    private final SplitPane mainSplitPane;
    private final Set<TaskListAgenda.Section> expandedSections = EnumSet.noneOf(TaskListAgenda.Section.class);
    private final Set<String> listedTaskIds = new LinkedHashSet<>();
    private final Set<String> checkedIds = new LinkedHashSet<>();
    private final Map<String, VBox> taskRows = new LinkedHashMap<>();
    private final Map<String, CheckBox> taskChecks = new LinkedHashMap<>();
    private final Map<TaskListAgenda.Section, TitledPane> collapsedPanes = new EnumMap<>(TaskListAgenda.Section.class);
    private final Map<TaskListAgenda.Section, Runnable> lazySectionBuilders = new EnumMap<>(TaskListAgenda.Section.class);
    private final List<String> visibleNavOrder = new ArrayList<>();
    private final PauseTransition searchDebounce = new PauseTransition(Duration.millis(180));
    private List<Task> tasks = List.of();
    private String selectedTaskId;
    private TextField searchField;
    private ComboBox<String> categoryFilter;
    private QuickFilter quickFilter = QuickFilter.ALL;
    private final Map<QuickFilter, ToggleButton> quickFilterButtons = new EnumMap<>(QuickFilter.class);
    private CheckBox selectListed;
    private Button deleteSelected;
    private boolean refreshingCategories;
    private boolean suppressingFilterEvents;

    public TaskManagementPanel(TaskService taskService, CategoryService categoryService,
                               StudyService studyService, HostServices hostServices,
                               Consumer<Node> showModal, Runnable closeModal) {
        this(taskService, categoryService, studyService, new DateTimeService(), hostServices, showModal, closeModal, true);
    }

    public TaskManagementPanel(TaskService taskService, CategoryService categoryService,
                               StudyService studyService, DateTimeService dateTimeService,
                               HostServices hostServices, Consumer<Node> showModal, Runnable closeModal,
                               boolean loadImmediately) {
        this(taskService, categoryService, studyService, dateTimeService, hostServices,
                showModal, closeModal, null, null, null, AppNavigator.noOp(), loadImmediately);
    }

    public TaskManagementPanel(TaskService taskService, CategoryService categoryService,
                               StudyService studyService, DateTimeService dateTimeService,
                               HostServices hostServices, Consumer<Node> showModal, Runnable closeModal,
                               ModalManager modalManager, ToastHost toastHost, UiPreferences uiPreferences,
                               boolean loadImmediately) {
        this(taskService, categoryService, studyService, dateTimeService, hostServices,
                showModal, closeModal, modalManager, toastHost, uiPreferences, AppNavigator.noOp(), loadImmediately);
    }

    public TaskManagementPanel(TaskService taskService, CategoryService categoryService,
                               StudyService studyService, DateTimeService dateTimeService,
                               HostServices hostServices, Consumer<Node> showModal, Runnable closeModal,
                               ModalManager modalManager, ToastHost toastHost, UiPreferences uiPreferences,
                               AppNavigator appNavigator, boolean loadImmediately) {
        this.taskService = taskService;
        this.categoryService = categoryService;
        this.studyService = studyService;
        this.dateTimeService = dateTimeService != null ? dateTimeService : new DateTimeService();
        this.showModal = showModal;
        this.closeModal = closeModal;
        this.hostServices = hostServices;
        this.modalManager = modalManager;
        this.toastHost = toastHost;
        this.uiPreferences = uiPreferences;
        this.appNavigator = appNavigator != null ? appNavigator : AppNavigator.noOp();
        this.taskCompletionFlow = new TaskCompletionFlow(
                studyService, taskService, this.dateTimeService, modalManager, showModal, closeModal);
        this.detailsNotesView = new MarkdownView(this::openValidatedLink, true);
        this.searchDebounce.setOnFinished(e -> rebuildTaskList());

        getStyleClass().add("panel-bg");
        setTop(new VBox(buildHeader(), buildToolbar()));
        taskList.setPadding(new Insets(12, 16, 20, 20));
        taskDetails.setPadding(new Insets(18));
        taskDetails.getStyleClass().add("task-details");
        listScroll = scrollPane(taskList);
        listScroll.setMinWidth(320);
        detailScroll = scrollPane(taskDetails);
        detailScroll.setMinWidth(300);
        detailScroll.setPrefWidth(440);
        mainSplitPane = new SplitPane(listScroll, detailScroll);
        mainSplitPane.getStyleClass().add("transparent-bg");
        double initialDivider = uiPreferences != null
                ? uiPreferences.getDividerPosition(UiPreferences.DIVIDER_TASKS, 0.58) : 0.58;
        mainSplitPane.setDividerPositions(initialDivider);
        SplitPane.setResizableWithParent(detailScroll, false);
        setCenter(mainSplitPane);
        if (loadImmediately) {
            refreshData();
        }
    }

    private LocalDate today() {
        return dateTimeService.getCurrentDate();
    }

    private void openValidatedLink(String url) {
        try {
            String validated = TaskService.validateLinkUrl(url);
            if (hostServices != null) {
                hostServices.showDocument(validated);
            }
        } catch (Exception ex) {
            showTaskError(ex);
        }
    }

    // ──────────────────────────────────────────────
    // UI CONSTRUCTION
    // ──────────────────────────────────────────────

    private HBox buildHeader() {
        HBox header = new HBox(15);
        header.setPadding(new Insets(20, 20, 10, 20));
        header.setAlignment(Pos.CENTER_LEFT);
        Label title = new Label("Task Management");
        TaskStyleUtils.fontBold(title, 24);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Button newTask = new Button("+ New Task");
        newTask.getStyleClass().add("btn-primary");
        newTask.setOnAction(e -> showTaskForm(null));
        header.getChildren().addAll(title, spacer, newTask);
        return header;
    }

    private VBox buildToolbar() {
        searchField = new TextField();
        searchField.setPromptText("Search tasks…");
        searchField.setAccessibleText("Search tasks");
        searchField.setPrefWidth(220);
        searchField.textProperty().addListener((obs, before, after) -> {
            if (!suppressingFilterEvents) {
                searchDebounce.playFromStart();
            }
        });
        categoryFilter = new ComboBox<>();
        categoryFilter.setAccessibleText("Category filter");
        categoryFilter.setPrefWidth(160);
        categoryFilter.setOnAction(e -> {
            if (!refreshingCategories && !suppressingFilterEvents) rebuildTaskList();
        });

        ToggleGroup filterGroup = new ToggleGroup();
        HBox quickPills = new HBox(6);
        quickPills.setAlignment(Pos.CENTER_LEFT);
        for (QuickFilter filter : QuickFilter.values()) {
            ToggleButton pill = new ToggleButton(filter.label);
            pill.setToggleGroup(filterGroup);
            pill.getStyleClass().addAll("btn-small", "filter-pill");
            pill.setSelected(filter == QuickFilter.ALL);
            pill.setUserData(filter);
            quickFilterButtons.put(filter, pill);
            quickPills.getChildren().add(pill);
        }
        filterGroup.selectedToggleProperty().addListener((obs, oldToggle, newToggle) -> {
            if (newToggle == null) {
                if (oldToggle != null) {
                    oldToggle.setSelected(true);
                }
                return;
            }
            quickFilter = (QuickFilter) newToggle.getUserData();
            if (!suppressingFilterEvents) {
                rebuildTaskList();
            }
        });

        selectListed = new CheckBox("Select listed tasks");
        selectListed.setTooltip(new Tooltip("Includes all tasks in matching families, even in collapsed sections."));
        selectListed.setOnAction(e -> {
            checkedIds.clear();
            if (selectListed.isSelected()) checkedIds.addAll(listedTaskIds);
            taskChecks.forEach((id, check) -> check.setSelected(checkedIds.contains(id)));
            updateBulkSelection();
        });
        deleteSelected = new Button("Delete selected (0)");
        deleteSelected.getStyleClass().addAll("btn-danger", "btn-small");
        deleteSelected.setOnAction(e -> deleteSelectedTasks());
        FlowPane filters = new FlowPane(10, 8, searchField, categoryFilter, quickPills);
        FlowPane bulk = new FlowPane(12, 8, selectListed, deleteSelected);
        VBox toolbar = new VBox(8, filters, bulk);
        toolbar.setPadding(new Insets(0, 20, 10, 20));
        return toolbar;
    }

    private ScrollPane scrollPane(Node content) {
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("transparent-bg");
        return scroll;
    }

    // ──────────────────────────────────────────────
    // TASK LIST AND SELECTION
    // ──────────────────────────────────────────────

    private boolean matchesFilters(Task task) {
        String search = searchField.getText() == null ? "" : searchField.getText().trim().toLowerCase(Locale.ROOT);
        String category = categoryFilter.getValue();
        boolean textMatch = search.isEmpty()
                || nvl(task.getTitle()).toLowerCase(Locale.ROOT).contains(search)
                || nvl(task.getDescription()).toLowerCase(Locale.ROOT).contains(search);
        boolean categoryMatch = category == null || "All".equals(category)
                || category.equalsIgnoreCase(task.getCategory());
        boolean quickMatch = switch (quickFilter) {
            case ALL -> true;
            case ACTIVE -> CalendarAgenda.isActive(task.getStatus());
            case OVERDUE -> task.getStatus() == TaskStatus.DELAYED
                    || (CalendarAgenda.isActive(task.getStatus())
                        && task.getDeadline() != null
                        && task.getDeadline().isBefore(today()));
            case RECURRING -> task.isRecurring();
        };
        return textMatch && categoryMatch && quickMatch;
    }

    private void rebuildTaskList() {
        searchDebounce.stop();
        taskList.getChildren().clear();
        listedTaskIds.clear();
        taskRows.clear();
        taskChecks.clear();
        collapsedPanes.clear();
        lazySectionBuilders.clear();
        Map<TaskListAgenda.Section, List<TaskListAgenda.Family>> sections =
                TaskListAgenda.build(today(), tasks, this::matchesFilters);
        if (sections.values().stream().allMatch(List::isEmpty)) {
            taskList.getChildren().add(detailLabel("No tasks match these filters."));
        }
        sections.forEach((section, families) -> {
            int count = families.stream().mapToInt(family -> 1 + family.children().size()).sum();
            if (count == 0 && !section.collapsed) return;
            for (TaskListAgenda.Family family : families) {
                listedTaskIds.add(family.parent().getId());
                for (Task child : family.children()) {
                    listedTaskIds.add(child.getId());
                }
            }
            String heading = section.title + " · " + count;
            VBox rows = new VBox(6);
            if (section.collapsed) {
                boolean[] built = {false};
                Runnable buildCollapsedRows = () -> {
                    if (built[0]) {
                        return;
                    }
                    built[0] = true;
                    populateSectionRows(rows, families);
                    rebuildVisibleNavOrder();
                    updateSelectionHighlight();
                };
                lazySectionBuilders.put(section, buildCollapsedRows);
                TitledPane pane = new TitledPane(heading, rows);
                pane.setAnimated(false);
                boolean expanded = expandedSections.contains(section);
                if (expanded) {
                    buildCollapsedRows.run();
                }
                pane.setExpanded(expanded);
                pane.expandedProperty().addListener((obs, before, isExpanded) -> {
                    if (isExpanded) {
                        expandedSections.add(section);
                        buildCollapsedRows.run();
                    } else {
                        expandedSections.remove(section);
                    }
                    rebuildVisibleNavOrder();
                });
                collapsedPanes.put(section, pane);
                taskList.getChildren().add(pane);
            } else {
                populateSectionRows(rows, families);
                Label label = new Label(heading);
                TaskStyleUtils.fontBold(label, 15);
                if (section == TaskListAgenda.Section.THIS_WEEK) {
                    label.setTooltip(new Tooltip("Tomorrow through the next 7 days, inclusive."));
                }
                taskList.getChildren().add(new VBox(8, label, rows));
            }
        });
        checkedIds.retainAll(listedTaskIds);
        rebuildVisibleNavOrder();
        updateBulkSelection();
        updateSelectionHighlight();
    }

    private void populateSectionRows(VBox rows, List<TaskListAgenda.Family> families) {
        rows.getChildren().clear();
        for (TaskListAgenda.Family family : families) {
            rows.getChildren().add(buildTaskRow(family.parent(), false, family.children()));
            for (Task child : family.children()) {
                rows.getChildren().add(buildTaskRow(child, true, List.of()));
            }
        }
    }

    private void rebuildVisibleNavOrder() {
        visibleNavOrder.clear();
        for (Node sectionNode : taskList.getChildren()) {
            if (sectionNode instanceof TitledPane pane) {
                if (pane.isExpanded() && pane.getContent() instanceof VBox rows) {
                    collectRowIds(rows);
                }
            } else if (sectionNode instanceof VBox box && box.getChildren().size() >= 2
                    && box.getChildren().get(1) instanceof VBox rows) {
                collectRowIds(rows);
            }
        }
    }

    private void collectRowIds(VBox rows) {
        for (Node rowWrapper : rows.getChildren()) {
            Object id = rowWrapper.getUserData();
            if (id instanceof String taskId) {
                visibleNavOrder.add(taskId);
            }
        }
    }

    /** Deep-link entry point from {@link AppNavigator}: clears blocking filters if needed and selects {@code taskId}. */
    public void selectTaskById(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            return;
        }
        if (tasks.stream().noneMatch(t -> taskId.equals(t.getId()))) {
            refreshData();
        }
        if (tasks.stream().noneMatch(t -> taskId.equals(t.getId()))) {
            return;
        }
        if (!listedTaskIds.contains(taskId)) {
            suppressingFilterEvents = true;
            try {
                searchDebounce.stop();
                if (searchField != null && !searchField.getText().isEmpty()) {
                    searchField.clear();
                }
                if (categoryFilter != null && !"All".equals(categoryFilter.getValue())) {
                    refreshingCategories = true;
                    try {
                        categoryFilter.setValue("All");
                    } finally {
                        refreshingCategories = false;
                    }
                }
                if (quickFilter != QuickFilter.ALL) {
                    quickFilter = QuickFilter.ALL;
                    ToggleButton allBtn = quickFilterButtons.get(QuickFilter.ALL);
                    if (allBtn != null) {
                        allBtn.setSelected(true);
                    }
                }
            } finally {
                suppressingFilterEvents = false;
            }
            searchDebounce.stop();
            rebuildTaskList();
        }
        // If the task lives inside a collapsed section, expand it lazily so its row exists.
        if (!taskRows.containsKey(taskId)) {
            Map<TaskListAgenda.Section, List<TaskListAgenda.Family>> sections =
                    TaskListAgenda.build(today(), tasks, this::matchesFilters);
            for (var entry : sections.entrySet()) {
                boolean present = entry.getValue().stream().anyMatch(f ->
                        taskId.equals(f.parent().getId())
                                || f.children().stream().anyMatch(c -> taskId.equals(c.getId())));
                if (present && entry.getKey().collapsed) {
                    expandedSections.add(entry.getKey());
                    Runnable builder = lazySectionBuilders.get(entry.getKey());
                    if (builder != null) {
                        builder.run();
                    }
                    TitledPane pane = collapsedPanes.get(entry.getKey());
                    if (pane != null) {
                        pane.setExpanded(true);
                    }
                    break;
                }
            }
        }
        selectTask(taskId);
        VBox row = taskRows.get(taskId);
        if (row != null) {
            row.requestFocus();
            scrollRowIntoView(row);
        }
    }

    private void scrollRowIntoView(Node row) {
        if (listScroll == null || row == null) {
            return;
        }
        if (!scrollRowIntoViewNow(row)) {
            javafx.application.Platform.runLater(() -> scrollRowIntoViewNow(row));
        }
    }

    private boolean scrollRowIntoViewNow(Node row) {
        if (listScroll == null || row == null) {
            return true;
        }
        taskList.applyCss();
        taskList.layout();
        double contentHeight = taskList.getBoundsInLocal().getHeight();
        double viewportHeight = listScroll.getViewportBounds().getHeight();
        if (viewportHeight <= 0) {
            return false;
        }
        if (contentHeight <= viewportHeight) {
            return true;
        }
        Bounds rowBounds = taskList.sceneToLocal(row.localToScene(row.getBoundsInLocal()));
        if (rowBounds == null) {
            return true;
        }
        double targetY = Math.max(0, Math.min(contentHeight - viewportHeight, rowBounds.getMinY() - 24));
        listScroll.setVvalue(targetY / (contentHeight - viewportHeight));
        return true;
    }

    private void moveSelectionBy(int delta) {
        if (visibleNavOrder.isEmpty()) {
            return;
        }
        int current = selectedTaskId == null ? -1 : visibleNavOrder.indexOf(selectedTaskId);
        int nextIndex = current < 0
                ? (delta >= 0 ? 0 : visibleNavOrder.size() - 1)
                : Math.max(0, Math.min(visibleNavOrder.size() - 1, current + delta));
        String nextId = visibleNavOrder.get(nextIndex);
        selectTask(nextId);
        VBox row = taskRows.get(nextId);
        if (row != null) {
            row.requestFocus();
            scrollRowIntoView(row);
        }
    }

    private HBox buildTaskRow(Task task, boolean child, List<Task> children) {
        CheckBox check = new CheckBox();
        check.setAccessibleText("Select " + taskTitle(task) + " for deletion");
        check.setSelected(checkedIds.contains(task.getId()));
        check.setOnAction(e -> {
            if (check.isSelected()) checkedIds.add(task.getId());
            else checkedIds.remove(task.getId());
            updateBulkSelection();
        });
        taskChecks.put(task.getId(), check);

        Label title = new Label(taskTitle(task));
        title.setWrapText(true);
        TaskStyleUtils.fontBold(title, 14);
        Label meta = detailLabel(deadlineText(task)
                + " · " + (task.getPriority() == null ? "No priority" : task.getPriority())
                + " · " + categoryName(task));
        FlowPane badges = new FlowPane(6, 4, statusBadge(task));
        LocalDate currentDate = today();
        if (task.isReminderDue(currentDate)) {
            badges.getChildren().add(TaskStyleUtils.createReminderBadge(
                    ChronoUnit.DAYS.between(currentDate, task.getDeadline())));
        }
        // A plain VBox rather than a Button: a Button sizes its graphic without
        // the row's width, so the wrapping labels inflated every row's height.
        VBox row = new VBox(5, title, meta, badges);
        if (!children.isEmpty()) row.getChildren().add(progressLabel(children));
        if (task.isRecurring()) row.getChildren().add(detailLabel(task.getRecurringSummary()));
        row.setFocusTraversable(true);
        row.setAccessibleRole(javafx.scene.AccessibleRole.BUTTON);
        row.setAccessibleText(taskTitle(task) + ", " + task.getStatus().getDisplayName()
                + ", " + deadlineText(task));
        row.setMaxWidth(Double.MAX_VALUE);
        row.setMinWidth(0);
        row.getStyleClass().add("task-list-row");
        row.setStyle("-fx-base: " + TaskStyleUtils.statusBackground(task.getStatus()) + ";");
        row.setOnMouseClicked(e -> {
            row.requestFocus();
            selectTask(task.getId());
        });
        row.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER || e.getCode() == KeyCode.SPACE) {
                selectTask(task.getId());
                e.consume();
            } else if (e.getCode() == KeyCode.DOWN) {
                selectedTaskId = task.getId();
                moveSelectionBy(1);
                e.consume();
            } else if (e.getCode() == KeyCode.UP) {
                selectedTaskId = task.getId();
                moveSelectionBy(-1);
                e.consume();
            }
        });
        taskRows.put(task.getId(), row);
        HBox.setHgrow(row, Priority.ALWAYS);
        HBox wrapper = new HBox(8, check, row);
        wrapper.setUserData(task.getId());
        wrapper.setAlignment(Pos.CENTER_LEFT);
        if (child) wrapper.setPadding(new Insets(0, 0, 0, 26));
        return wrapper;
    }

    private void updateBulkSelection() {
        int count = checkedIds.size();
        selectListed.setDisable(listedTaskIds.isEmpty());
        selectListed.setSelected(count > 0 && count == listedTaskIds.size());
        selectListed.setIndeterminate(count > 0 && count < listedTaskIds.size());
        deleteSelected.setText("Delete selected (" + count + ")");
        deleteSelected.setDisable(count == 0);
    }

    private void selectTask(String id) {
        boolean changed = !Objects.equals(selectedTaskId, id);
        selectedTaskId = id;
        updateSelectionHighlight();
        renderSelectedTask();
        if (changed) detailScroll.setVvalue(0);
    }

    private static String deadlineText(Task task) {
        String due = task.getDeadline() == null ? "No deadline" : "Due " + task.getDeadline();
        return task.getStatus() == TaskStatus.POSTPONED ? due + " · " + resumeText(task) : due;
    }

    private static String resumeText(final Task task) {
        return task.getResumeOn() == null ? "Resume manually" : "Resumes " + task.getResumeOn();
    }

    private void updateSelectionHighlight() {
        taskRows.forEach((id, row) -> row.pseudoClassStateChanged(SELECTED, id.equals(selectedTaskId)));
    }

    // ──────────────────────────────────────────────
    // SELECTED TASK DETAILS
    // ──────────────────────────────────────────────

    private void renderSelectedTask() {
        taskDetails.getChildren().clear();
        Task task = tasks.stream().filter(t -> t.getId().equals(selectedTaskId)).findFirst().orElse(null);
        if (task == null) {
            selectedTaskId = null;
            taskDetails.getChildren().add(detailLabel("Select a task to see its details."));
            return;
        }
        try {
            Label title = new Label(taskTitle(task));
            title.setWrapText(true);
            TaskStyleUtils.fontBold(title, 20);
            taskDetails.getChildren().addAll(title, statusBadge(task), buildTaskActions(task));
            if (task.getParentId() != null) {
                tasks.stream().filter(t -> t.getId().equals(task.getParentId())).findFirst().ifPresent(parent -> {
                    Hyperlink link = new Hyperlink("Parent: " + taskTitle(parent));
                    link.setWrapText(true);
                    link.setOnAction(e -> selectTask(parent.getId()));
                    taskDetails.getChildren().add(link);
                });
            }
            taskDetails.getChildren().addAll(
                    detailLabel("Due date: " + (task.getDeadline() == null ? "No deadline" : task.getDeadline())),
                    detailLabel("Priority: " + (task.getPriority() == null ? "None" : task.getPriority())),
                    detailLabel("Category: " + categoryName(task)),
                    detailLabel("Reminder: " + task.reminderDate().map(date -> date + " ("
                            + task.getRemindDaysBefore() + " days before)").orElse("None")));
            if (task.getStatus() == TaskStatus.POSTPONED) {
                taskDetails.getChildren().add(detailLabel(resumeText(task)));
            }
            if (task.isRecurring()) {
                taskDetails.getChildren().add(detailLabel(task.getRecurringSummary()
                        + " · From " + task.getRecurrenceAnchor()
                        + (task.getRecurrenceEndDate() == null ? " · No end date"
                                : " · Until " + task.getRecurrenceEndDate())));
            }
            if (!nvl(task.getDescription()).isBlank()) taskDetails.getChildren().add(detailLabel(task.getDescription()));
            taskDetails.getChildren().add(detailLabel("Done when: "
                    + (nvl(task.getDoneCriteria()).isBlank() ? "Not specified" : task.getDoneCriteria())));
            TaskService.TaskEstimates estimates = computeEstimatesFromLoadedTasks(task);
            taskDetails.getChildren().addAll(
                    detailLabel("Own estimate: " + (estimates.plannedHours() == null ? "Not set" : estimates.plannedHours() + " h")),
                    detailLabel("Subtasks' total: " + (estimates.subtaskHours() == null ? "Not set" : estimates.subtaskHours() + " h")));
            if (task.getParentId() == null) taskDetails.getChildren().add(buildSubtasks(task));
            VBox goals = new VBox(8);
            populateGoalHistory(goals, task);
            taskDetails.getChildren().addAll(new Separator(), goals, new Separator(), detailHeading("Notes"));
            if (nvl(task.getNotes()).isBlank()) {
                taskDetails.getChildren().add(detailLabel("No notes yet."));
            } else {
                detailsNotesView.setMarkdown(task.getNotes());
                taskDetails.getChildren().add(detailsNotesView);
            }
            taskDetails.getChildren().add(detailHeading("Links"));
            List<TaskLink> links = taskService.getTaskLinks(task);
            if (links.isEmpty()) taskDetails.getChildren().add(detailLabel("No links yet."));
            for (TaskLink link : links) {
                Hyperlink open = new Hyperlink(nvl(link.title()).isBlank() ? link.url() : link.title());
                open.setWrapText(true);
                open.setMaxWidth(Double.MAX_VALUE);
                open.setTooltip(new Tooltip(link.url()));
                open.setOnAction(e -> openValidatedLink(link.url()));
                taskDetails.getChildren().add(open);
            }
        } catch (Exception ex) {
            Label error = detailLabel("Could not load task details: " + ex.getMessage());
            TaskStyleUtils.textColor(error, TaskStyleUtils.COLOR_DANGER);
            Button retry = new Button("Retry");
            retry.setOnAction(e -> refreshData());
            taskDetails.getChildren().addAll(error, retry);
        }
    }

    private FlowPane buildTaskActions(Task task) {
        Button edit = new Button("Edit");
        edit.getStyleClass().addAll("btn-primary", "btn-small");
        edit.setOnAction(e -> showTaskForm(task));
        FlowPane actions = new FlowPane(6, 6, edit);
        if (task.getStatus() != TaskStatus.COMPLETED && task.getStatus() != TaskStatus.CANCELLED) {
            Button done = new Button("Done");
            done.getStyleClass().addAll("btn-success", "btn-small");
            done.setOnAction(e -> completeTaskWithConfirmation(task));
            actions.getChildren().add(done);
        }
        if (task.getStatus() == TaskStatus.DELAYED || task.getStatus() == TaskStatus.POSTPONED) {
            Button reschedule = new Button(task.getStatus() == TaskStatus.POSTPONED
                    ? "Set resume date" : "Reschedule");
            reschedule.getStyleClass().add("btn-small");
            reschedule.setOnAction(e -> showRescheduleDialog(task));
            actions.getChildren().add(reschedule);
        }
        Button delete = new Button("Delete");
        delete.getStyleClass().addAll("btn-danger", "btn-small");
        delete.setOnAction(e -> deleteTask(task));
        actions.getChildren().add(delete);
        return actions;
    }

    private VBox buildSubtasks(Task task) {
        List<Task> children = tasks.stream().filter(t -> task.getId().equals(t.getParentId())).toList();
        VBox box = new VBox(6, detailHeading("Subtasks"), progressLabel(children));
        ProgressBar progress = new ProgressBar(Task.progress(children).percentage() / 100.0);
        progress.setMaxWidth(Double.MAX_VALUE);
        box.getChildren().add(progress);
        for (Task child : children) {
            Hyperlink link = new Hyperlink(taskTitle(child) + " · " + child.getStatus().getDisplayName());
            link.setWrapText(true);
            link.setOnAction(e -> selectTask(child.getId()));
            box.getChildren().add(link);
        }
        Button add = new Button("Add subtask");
        add.getStyleClass().add("btn-small");
        add.setOnAction(e -> showTaskForm(null, task));
        box.getChildren().add(add);
        return box;
    }

    private Label progressLabel(List<Task> children) {
        Task.Progress progress = Task.progress(children);
        Label label = detailLabel(progress.completed() + "/" + count(progress.total(), "subtask")
                + " · " + progress.percentage() + "%");
        label.setTooltip(new Tooltip("Cancelled subtasks are excluded."));
        return label;
    }

    private Label statusBadge(Task task) {
        Label badge = TaskStyleUtils.createAttemptBadge(task.getStatus().getDisplayName(),
                TaskStyleUtils.statusTextColor(task.getStatus()), TaskStyleUtils.statusBadgeBg(task.getStatus()));
        badge.setGraphic(TaskStyleUtils.iconLabel(TaskStyleUtils.statusEmoji(task.getStatus()), 11));
        return badge;
    }

    private Label detailLabel(String text) {
        Label label = new Label(text);
        label.setWrapText(true);
        TaskStyleUtils.fontNormal(label, 12);
        return label;
    }

    private Label detailHeading(String text) {
        Label label = new Label(text);
        TaskStyleUtils.fontBold(label, 14);
        return label;
    }

    private TaskService.TaskEstimates computeEstimatesFromLoadedTasks(Task task) {
        List<Task> estimated = tasks.stream()
                .filter(child -> task.getId().equals(child.getParentId()))
                .filter(child -> child.getStatus() != TaskStatus.CANCELLED && child.getEstimatedHours() != null)
                .toList();
        Long sum = estimated.isEmpty() ? null : estimated.stream().mapToLong(Task::getEstimatedHours).sum();
        return new TaskService.TaskEstimates(task.getEstimatedHours(), sum);
    }

    private String taskTitle(Task task) {
        return nvl(task.getTitle()).isBlank() ? "(Untitled task)" : task.getTitle().trim();
    }

    private String categoryName(Task task) {
        return nvl(task.getCategory()).isBlank() ? "Uncategorized" : task.getCategory();
    }

    private void populateGoalHistory(VBox pane, Task task) {
        pane.getChildren().clear();

        HBox toolbar = new HBox(8);
        toolbar.setAlignment(Pos.CENTER_LEFT);

        Label heading = new Label("Goal history");
        TaskStyleUtils.fontBold(heading, 12);
        TaskStyleUtils.textColor(heading, TaskStyleUtils.COLOR_PRIMARY);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button addGoalBtn = new Button("+ Plan Goal");
        addGoalBtn.getStyleClass().addAll("btn-purple", "btn-small");
        addGoalBtn.setOnAction(e -> showTaskGoalForm(task, null, pane));
        toolbar.getChildren().addAll(heading, spacer, addGoalBtn);
        pane.getChildren().add(toolbar);

        List<StudyGoal> attempts = StudyGoal.findByTaskId(task.getId());

        if (attempts.isEmpty()) {
            Label empty = new Label("No attempts have been planned for this task yet.");
            empty.setWrapText(true);
            TaskStyleUtils.fontNormal(empty, 12);
            TaskStyleUtils.textColor(empty, TaskStyleUtils.COLOR_MUTED);
            pane.getChildren().add(empty);
            return;
        }

        Map<String, List<StudyGoal>> attemptsByGoal = attempts.stream()
                .collect(Collectors.groupingBy(StudyGoal::getId, LinkedHashMap::new, Collectors.toList()));
        attemptsByGoal.values().forEach(goalAttempts ->
                goalAttempts.sort(Comparator.comparingInt(StudyGoal::getAttemptNumber)));

        long achieved = attempts.stream().filter(StudyGoal::isAchieved).count();
        long missed = attempts.stream()
                .filter(goal -> goal.getAttemptOutcome() == StudyGoal.AttemptOutcome.MISSED)
                .count();
        long active = attempts.stream()
                .filter(goal -> goal.getAttemptOutcome() == StudyGoal.AttemptOutcome.PENDING
                        && goal.getStatus() == StudyGoal.GoalStatus.ACTIVE)
                .count();
        int score = (int) (achieved - missed);

        FlowPane stats = new FlowPane(6, 4);
        stats.setPadding(new Insets(0, 0, 4, 0));
        stats.getChildren().addAll(
                createStatChip("Goals " + attemptsByGoal.size(), TaskStyleUtils.COLOR_PRIMARY),
                createStatChip("Attempts " + attempts.size(), TaskStyleUtils.COLOR_PRIMARY),
                createStatChip("Done " + achieved, TaskStyleUtils.COLOR_SUCCESS),
                createStatChip("Missed " + missed, TaskStyleUtils.COLOR_DANGER),
                createStatChip("Active " + active, TaskStyleUtils.COLOR_PRIMARY),
                createStatChip("Lifetime net " + String.format("%+d", score), TaskStyleUtils.COLOR_PURPLE)
        );
        pane.getChildren().add(stats);

        for (List<StudyGoal> goalAttempts : attemptsByGoal.values()) {
            pane.getChildren().add(createGoalAttemptTimeline(task, goalAttempts, pane));
        }
    }

    private Label createStatChip(String text, String textColor) {
        return TaskStyleUtils.createAttemptBadge(text, textColor, TaskStyleUtils.TINT_NEUTRAL);
    }

    private VBox createGoalAttemptTimeline(Task task, List<StudyGoal> attempts, VBox ownerPane) {
        StudyGoal latest = attempts.get(attempts.size() - 1);

        VBox card = new VBox(8);
        card.setPadding(new Insets(10));
        card.getStyleClass().add("task-goal-card");

        Label title = new Label(shorten(latest.getDescription(), 90)
                + TaskStyleUtils.criteriaProgress(latest.getCriteria()));
        TaskStyleUtils.fontSemiBold(title, 12);
        title.setWrapText(true);

        Label parentBadge = new Label(parentStatusLabel(latest));
        parentBadge.setStyle("-fx-background-color: " + parentStatusBackground(latest)
                + "; -fx-background-radius: 8; -fx-padding: 2 8;");
        TaskStyleUtils.fontBold(parentBadge, 10);
        TaskStyleUtils.textColor(parentBadge, parentStatusColor(latest));

        FlowPane actions = new FlowPane(6, 6);

        Button editBtn = new Button("Edit");
        editBtn.getStyleClass().addAll("btn-primary", "btn-small");
        editBtn.setOnAction(e -> showTaskGoalForm(task, latest, ownerPane));
        actions.getChildren().add(editBtn);

        if (canPlanAnotherAttempt(latest)) {
            Button planBtn = new Button("Plan");
            planBtn.getStyleClass().addAll("btn-orange", "btn-small");
            planBtn.setOnAction(e -> showPlanGoalAttemptForm(task, latest, ownerPane));
            actions.getChildren().add(planBtn);
        }

        actions.getChildren().add(GoalActions.menu(latest, studyService, today(),
                () -> {
                    appNavigator.notifyDataChanged();
                    populateGoalHistory(ownerPane, task);
                }, modalManager));

        VBox header = new VBox(6, title, parentBadge, actions);
        if (latest.isDropped() && latest.getDropReason() != null) {
            Label reason = new Label("Reason: " + latest.getDropReason());
            reason.setWrapText(true);
            header.getChildren().add(reason);
        }

        Label summary = new Label("Latest attempt " + latest.getAttemptNumber()
                + " | " + attempts.size() + " total attempt" + (attempts.size() == 1 ? "" : "s"));
        TaskStyleUtils.fontNormal(summary, 11);
        TaskStyleUtils.textColor(summary, TaskStyleUtils.COLOR_MUTED);
        summary.setWrapText(true);

        VBox timeline = new VBox(4);
        for (StudyGoal attempt : attempts) {
            timeline.getChildren().add(createAttemptTimelineRow(attempt));
        }
        timeline.setVisible(false);
        timeline.setManaged(false);

        Button toggleAttemptsBtn = new Button("Show attempts");
        toggleAttemptsBtn.getStyleClass().addAll("btn-gray", "btn-small");
        toggleAttemptsBtn.setOnAction(e -> {
            boolean show = !timeline.isManaged();
            timeline.setVisible(show);
            timeline.setManaged(show);
            toggleAttemptsBtn.setText(show ? "Hide attempts" : "Show attempts");
        });

        VBox summaryRow = new VBox(6, summary, toggleAttemptsBtn);

        card.getChildren().addAll(header, summaryRow, timeline);
        return card;
    }

    private boolean canPlanAnotherAttempt(StudyGoal goal) {
        return goal.getStatus() == StudyGoal.GoalStatus.ACTIVE
                && goal.getAttemptOutcome() != StudyGoal.AttemptOutcome.PENDING
                && !goal.isAchieved();
    }

    private FlowPane createAttemptTimelineRow(StudyGoal attempt) {
        FlowPane row = new FlowPane(8, 4);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(4, 6, 4, 6));
        row.setStyle("-fx-background-color: " + TaskStyleUtils.TINT_NEUTRAL + "; -fx-background-radius: 4;"
                + " -fx-border-color: transparent transparent transparent " + attemptStatusColor(attempt) + ";"
                + " -fx-border-width: 0 0 0 4; -fx-border-radius: 4;");

        Label marker = TaskStyleUtils.iconLabel(attemptIcon(attempt), 11);
        TaskStyleUtils.textColor(marker, attemptStatusColor(attempt));

        Label attemptLabel = new Label("Attempt " + attempt.getAttemptNumber());
        TaskStyleUtils.fontSemiBold(attemptLabel, 11);
        attemptLabel.setMinWidth(72);

        Label dateLabel = new Label(attempt.getDate().toString());
        TaskStyleUtils.fontNormal(dateLabel, 11);
        dateLabel.setMinWidth(82);
        TaskStyleUtils.textColor(dateLabel, TaskStyleUtils.COLOR_MUTED);

        Label status = new Label(attemptStatusLabel(attempt));
        status.setStyle("-fx-background-color: " + attemptStatusBackground(attempt)
                + "; -fx-background-radius: 8; -fx-padding: 1 7;");
        TaskStyleUtils.fontBold(status, 10);
        TaskStyleUtils.textColor(status, attemptStatusColor(attempt));

        row.getChildren().addAll(marker, attemptLabel, dateLabel, status);
        return row;
    }

    private String parentStatusLabel(StudyGoal goal) {
        if (goal.getStatus() == StudyGoal.GoalStatus.ACHIEVED) {
            return "Achieved";
        }
        if (goal.getStatus() == StudyGoal.GoalStatus.ABANDONED) {
            return "Dropped";
        }
        return goal.getAttemptOutcome() == StudyGoal.AttemptOutcome.PENDING ? "Active" : "Needs retry";
    }

    private String parentStatusColor(StudyGoal goal) {
        if (goal.getStatus() == StudyGoal.GoalStatus.ACHIEVED) {
            return TaskStyleUtils.COLOR_SUCCESS;
        }
        if (goal.isDropped()) {
            return TaskStyleUtils.COLOR_MUTED;
        }
        return goal.getAttemptOutcome() == StudyGoal.AttemptOutcome.PENDING
                ? TaskStyleUtils.COLOR_PRIMARY : TaskStyleUtils.retryTextColor();
    }

    private String parentStatusBackground(StudyGoal goal) {
        if (goal.getStatus() == StudyGoal.GoalStatus.ACHIEVED) {
            return TaskStyleUtils.TINT_SUCCESS;
        }
        if (goal.isDropped()) {
            return TaskStyleUtils.TINT_NEUTRAL;
        }
        return goal.getAttemptOutcome() == StudyGoal.AttemptOutcome.PENDING
                ? TaskStyleUtils.TINT_PRIMARY : TaskStyleUtils.retryBackgroundColor();
    }

    private String attemptIcon(StudyGoal attempt) {
        return switch (attempt.getAttemptOutcome()) {
            case ACHIEVED -> "\u2713";
            case MISSED -> "\u2715";
            case PENDING -> "\u25CB";
            case DROPPED -> "−";
        };
    }

    private String attemptStatusLabel(StudyGoal attempt) {
        if (attempt.getStatus() == StudyGoal.GoalStatus.ABANDONED
                && attempt.getAttemptOutcome() == StudyGoal.AttemptOutcome.PENDING) {
            return "Dropped";
        }
        return switch (attempt.getAttemptOutcome()) {
            case ACHIEVED -> "Achieved";
            case MISSED -> "Missed";
            case PENDING -> "Pending";
            case DROPPED -> "Dropped";
        };
    }

    private String attemptStatusColor(StudyGoal attempt) {
        return TaskStyleUtils.attemptTextColor(attempt);
    }

    private String attemptStatusBackground(StudyGoal attempt) {
        return TaskStyleUtils.attemptBackgroundColor(attempt);
    }

    private String shorten(String text, int maxLength) {
        if (text == null) {
            return "";
        }
        return text.length() > maxLength ? text.substring(0, maxLength - 3) + "..." : text;
    }

    private void showTaskGoalForm(Task task, StudyGoal existingGoal, VBox ownerPane) {
        boolean isNew = existingGoal == null;

        VBox form = new VBox(12);
        form.setPadding(new Insets(24));
        form.getStyleClass().add("modal-content-light");
        form.setMaxWidth(500);
        form.setMaxHeight(Region.USE_PREF_SIZE);

        Label title = new Label(isNew ? "Plan Goal for Task" : "Edit Goal");
        TaskStyleUtils.fontBold(title, 18);

        Label taskLabel = new Label(task.getTitle());
        TaskStyleUtils.fontSemiBold(taskLabel, 12);
        TaskStyleUtils.textColor(taskLabel, TaskStyleUtils.COLOR_MUTED);
        taskLabel.setWrapText(true);

        GoalEditFields fields = new GoalEditFields(existingGoal, today(), today());

        Button saveBtn = new Button(isNew ? "Plan Goal" : "Save Goal");
        saveBtn.getStyleClass().add("btn-primary");
        Button cancelBtn = new Button("Cancel");
        cancelBtn.getStyleClass().add("btn-cancel");
        cancelBtn.setOnAction(e -> closeModal.run());

        saveBtn.setOnAction(e -> {
            try {
                if (isNew) {
                    fields.create(studyService, task.getId());
                } else {
                    fields.save(studyService, existingGoal);
                }
                closeModal.run();
                if (isNew) {
                    refreshAfterMutation(); // planning a goal moves an open task to In progress
                } else {
                    appNavigator.notifyDataChanged();
                    populateGoalHistory(ownerPane, task);
                }
            } catch (Exception ex) {
                fields.showError(ex.getMessage());
            }
        });

        HBox buttons = new HBox(10, cancelBtn, saveBtn);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        form.getChildren().addAll(title, new Label("Task:"), taskLabel, fields.view(), buttons);

        showModal.accept(wrapGoalModal(form));
    }

    private void showPlanGoalAttemptForm(Task task, StudyGoal goal, VBox ownerPane) {
        VBox form = new VBox(12);
        form.setPadding(new Insets(24));
        form.getStyleClass().add("modal-content-light");
        form.setMaxWidth(460);
        form.setMaxHeight(Region.USE_PREF_SIZE);

        Label title = new Label("Plan Goal");
        TaskStyleUtils.fontBold(title, 18);

        Label description = new Label(goal.getDescription());
        TaskStyleUtils.fontNormal(description, 13);
        description.setWrapText(true);

        DatePicker datePicker = new DatePicker(today());
        datePicker.setMaxWidth(Double.MAX_VALUE);
        datePicker.setDayCellFactory(picker -> new DateCell() {
            @Override
            public void updateItem(LocalDate item, boolean empty) {
                super.updateItem(item, empty);
                boolean disabled = empty || item == null || item.isBefore(today());
                setDisable(disabled);
                getStyleClass().remove("date-cell-disabled");
                if (disabled && !empty && item != null) {
                    getStyleClass().add("date-cell-disabled");
                }
            }
        });
        GoalActions.ChecklistChoice checklist = GoalActions.ChecklistChoice.forGoal(goal, datePicker, today());

        Button planBtn = new Button("Plan Goal");
        planBtn.getStyleClass().add("btn-orange");
        Button cancelBtn = new Button("Cancel");
        cancelBtn.getStyleClass().add("btn-cancel");
        cancelBtn.setOnAction(e -> closeModal.run());

        planBtn.setOnAction(e -> {
            try {
                TaskStyleUtils.commitDatePicker(datePicker);
                LocalDate plannedDate = datePicker.getValue();
                if (plannedDate == null) {
                    showInlineError(form, "Planned date is required.");
                    return;
                }
                boolean created = studyService.planGoalAttempt(goal.getId(), plannedDate,
                        checklist == null ? null : checklist.value());
                if (!created) {
                    showInlineError(form, "This goal already has a pending attempt or cannot be replanned.");
                    return;
                }
                closeModal.run();
                appNavigator.notifyDataChanged();
                populateGoalHistory(ownerPane, task);
            } catch (Exception ex) {
                showInlineError(form, ex.getMessage());
            }
        });

        HBox buttons = new HBox(10, cancelBtn, planBtn);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        form.getChildren().addAll(title, new Label("Goal:"), description, new Label("Date:"), datePicker);
        if (checklist != null) {
            form.getChildren().add(checklist.view);
        }
        form.getChildren().add(buttons);
        showModal.accept(wrapGoalModal(form));
    }

    private ScrollPane wrapGoalModal(VBox form) {
        ScrollPane wrapper = new ScrollPane(form);
        wrapper.setFitToWidth(true);
        wrapper.getStyleClass().add("transparent-bg");
        wrapper.setMaxWidth(520);
        wrapper.setMaxHeight(560);
        return wrapper;
    }

    // ──────────────────────────────────────────────
    // TASK FORM (modal overlay)
    // ──────────────────────────────────────────────

    /** "1 subtask", "3 subtasks". */
    private static String count(int n, String noun) {
        return n + " " + noun + (n == 1 ? "" : "s");
    }

    private Map<String, Task> tasksByIdMap() {
        Map<String, Task> map = new LinkedHashMap<>();
        for (Task t : tasks) {
            map.putIfAbsent(t.getId(), t);
        }
        return map;
    }

    private void completeTaskWithConfirmation(Task task) {
        taskCompletionFlow.completeTask(
                task,
                taskTitle(task),
                tasksByIdMap(),
                () -> {
                    notifySuccess("Task completed.");
                    refreshAfterMutation();
                },
                msg -> showTaskError(new RuntimeException(msg)));
    }

    private void deleteTask(Task task) {
        try {
            int childCount = Task.findSubtasks(task.getId()).size();
            String message = "Delete \"" + taskTitle(task) + "\"?";
            if (childCount == 1) message += "\nThis also deletes its subtask, even if it is cancelled.";
            if (childCount > 1) message += "\nThis also deletes all " + childCount + " subtasks, including cancelled ones.";
            message += "\nNotes, links and reschedules are deleted. Goals and study sessions are kept without their task links.";
            if (modalManager != null) {
                modalManager.confirm(
                        "Delete Task",
                        message,
                        "Delete",
                        "btn-danger",
                        () -> {
                            try {
                                taskService.removeTask(task, childCount);
                                notifySuccess("Task deleted.");
                                refreshAfterMutation();
                            } catch (Exception ex) {
                                showTaskError(ex);
                            }
                        });
                return;
            }
            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION, message, ButtonType.OK, ButtonType.CANCEL);
            confirm.setTitle("Delete Task");
            confirm.setHeaderText(null);
            confirm.initOwner(getScene() != null ? getScene().getWindow() : null);
            if (confirm.showAndWait().filter(ButtonType.OK::equals).isPresent()) {
                taskService.removeTask(task, childCount);
                refreshAfterMutation();
            }
        } catch (Exception ex) {
            showTaskError(ex);
        }
    }

    private void deleteSelectedTasks() {
        try {
            List<String> ids = List.copyOf(checkedIds);
            TaskService.DeletionPreview preview = taskService.previewTaskDeletion(ids);
            if (preview.totalTasks() == 0) return;
            String message = "Delete " + count(preview.totalTasks(), "task") + " in total?"
                    + (preview.subtasks() == 0 ? "" : "\nThis deletes " + count(preview.subtasks(), "subtask")
                            + " with their parents, including children that are not selected.")
                    + "\nNotes, links and reschedules are deleted. Goals and study sessions are kept without their task links.";
            if (modalManager != null) {
                modalManager.confirm(
                        "Delete Selected Tasks",
                        message,
                        "Delete",
                        "btn-danger",
                        () -> {
                            try {
                                taskService.batchDeleteTasks(ids, preview.subtasks());
                                notifySuccess("Deleted " + count(preview.totalTasks(), "task") + ".");
                                refreshAfterMutation();
                            } catch (Exception ex) {
                                showTaskError(ex);
                            }
                        });
                return;
            }
            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION, message, ButtonType.OK, ButtonType.CANCEL);
            confirm.setTitle("Delete Selected Tasks");
            confirm.setHeaderText(null);
            confirm.initOwner(getScene() != null ? getScene().getWindow() : null);
            if (confirm.showAndWait().filter(ButtonType.OK::equals).isPresent()) {
                taskService.batchDeleteTasks(ids, preview.subtasks());
                refreshAfterMutation();
            }
        } catch (Exception ex) {
            showTaskError(ex);
        }
    }

    private void notifySuccess(String message) {
        if (toastHost != null) {
            toastHost.success(message);
        }
    }

    private void showTaskError(Exception ex) {
        if (toastHost != null) {
            toastHost.error(ex.getMessage() != null ? ex.getMessage() : "Task action failed.");
            return;
        }
        if (modalManager != null) {
            modalManager.showError("Task Error", ex.getMessage());
            return;
        }
        Alert error = new Alert(Alert.AlertType.ERROR, ex.getMessage(), ButtonType.OK);
        error.initOwner(getScene() != null ? getScene().getWindow() : null);
        error.showAndWait();
    }

    private void showTaskForm(Task existingTask) {
        showTaskForm(existingTask, null);
    }

    private void showTaskForm(Task existingTask, Task selectedParent) {
        boolean isNew = existingTask == null;

        VBox form = new VBox(12);
        form.setPadding(new Insets(24));
        form.getStyleClass().add("modal-content-light");
        form.setMaxWidth(520);
        form.setMaxHeight(Region.USE_PREF_SIZE);

        Label formTitle = new Label(isNew ? selectedParent == null ? "+ New Task" : "+ Add subtask" : "Edit Task");
        TaskStyleUtils.fontBold(formTitle, 18);

        // Title
        TextField titleField = new TextField(isNew ? "" : existingTask.getTitle());
        titleField.setPromptText("Task title *");

        // Description
        TextArea descArea = new TextArea(isNew ? "" : nvl(existingTask.getDescription()));
        descArea.setPromptText("Description (optional)");
        descArea.setPrefRowCount(3);
        descArea.setWrapText(true);

        TextArea doneArea = new TextArea(isNew ? "" : nvl(existingTask.getDoneCriteria()));
        doneArea.setPromptText("What done means (optional)");
        doneArea.setPrefRowCount(2);
        doneArea.setWrapText(true);

        TextField estimateField = new TextField(isNew || existingTask.getEstimatedHours() == null
                ? "" : existingTask.getEstimatedHours().toString());
        estimateField.setPromptText("Estimated whole hours (optional)");

        ComboBox<Task> parentCombo = new ComboBox<>();
        parentCombo.setMaxWidth(Double.MAX_VALUE);
        parentCombo.getItems().add(null);
        List<Task> availableTasks = !this.tasks.isEmpty() ? this.tasks : taskService.getTasks();
        parentCombo.getItems().addAll(availableTasks.stream()
                .filter(t -> t.getParentId() == null)
                .filter(t -> isNew || !t.getId().equals(existingTask.getId())).toList());
        parentCombo.setCellFactory(lv -> parentCell());
        parentCombo.setButtonCell(parentCell());
        parentCombo.setValue(selectedParent != null ? selectedParent : isNew ? null
                : parentCombo.getItems().stream().filter(Objects::nonNull)
                    .filter(t -> t.getId().equals(existingTask.getParentId())).findFirst().orElse(null));
        Label hierarchyHint = new Label("One level only. Completing a parent also completes unfinished subtasks. "
                + "Recurring parents never auto-complete; completing recurring tasks ends all future occurrences. "
                + "Adding or reopening unfinished work reopens a completed parent.");
        hierarchyHint.setWrapText(true);
        TaskStyleUtils.fontNormal(hierarchyHint, 11);
        TaskStyleUtils.textColor(hierarchyHint, TaskStyleUtils.COLOR_MUTED);

        TextArea notesArea = new TextArea(isNew ? "" : nvl(existingTask.getNotes()));
        notesArea.setPromptText("Markdown notes: headings, lists, tables, **bold**…");
        notesArea.setPrefRowCount(6);
        notesArea.setWrapText(true);
        TitledPane preview = new TitledPane("Read notes", null);
        preview.setExpanded(false);
        MarkdownView notesView = new MarkdownView(this::openValidatedLink, true);
        ScrollPane previewScroll = new ScrollPane(notesView);
        previewScroll.setFitToWidth(true);
        previewScroll.setPrefHeight(220);
        previewScroll.getStyleClass().add("transparent-bg");
        PauseTransition previewDebounce = new PauseTransition(Duration.millis(250));
        Runnable renderNotes = () -> notesView.setMarkdown(notesArea.getText());
        previewDebounce.setOnFinished(e -> {
            if (preview.isExpanded()) {
                renderNotes.run();
            }
        });
        preview.setContent(previewScroll);
        preview.expandedProperty().addListener((obs, before, expanded) -> {
            if (expanded) {
                previewDebounce.stop();
                renderNotes.run();
            }
        });
        notesArea.textProperty().addListener((obs, before, text) -> {
            if (preview.isExpanded()) {
                previewDebounce.playFromStart();
            }
        });
        TaskLinksEditor linksEditor = new TaskLinksEditor(isNew ? List.of() : taskService.getTaskLinks(existingTask),
                this::openValidatedLink, this::showTaskError);

        // Category
        ComboBox<TaskCategory> catCombo = new ComboBox<>();
        catCombo.setPromptText("Category *");
        catCombo.setMaxWidth(Double.MAX_VALUE);
        catCombo.getItems().addAll(categoryService.getCategories());
        if (!isNew) {
            catCombo.getItems().stream()
                .filter(c -> c.name().equals(existingTask.getCategory()))
                .findFirst().ifPresent(catCombo::setValue);
        }

        // New category inline
        TextField newCatField = new TextField();
        newCatField.setPromptText("Or type new category name…");
        Button addCatBtn = new Button("+ Add");
        addCatBtn.getStyleClass().addAll("btn-primary", "btn-small");
        addCatBtn.setOnAction(e -> {
            String name = newCatField.getText().trim();
            if (name.isEmpty()) return;
            if (categoryService.getCategories().stream().noneMatch(c -> c.name().equalsIgnoreCase(name))) {
                categoryService.addCategory(name);
            }
            catCombo.getItems().setAll(categoryService.getCategories());
            catCombo.getItems().stream().filter(c -> c.name().equalsIgnoreCase(name))
                    .findFirst().ifPresent(catCombo::setValue);
            newCatField.clear();
        });
        HBox newCatRow = new HBox(8, newCatField, addCatBtn);
        HBox.setHgrow(newCatField, Priority.ALWAYS);
        newCatRow.setAlignment(Pos.CENTER_LEFT);

        // Priority
        ComboBox<Integer> priorityCombo = new ComboBox<>();
        priorityCombo.setPromptText("Priority *");
        priorityCombo.setMaxWidth(Double.MAX_VALUE);
        priorityCombo.getItems().addAll(5, 4, 3, 2, 1);
        priorityCombo.setCellFactory(lv -> starCell());
        priorityCombo.setButtonCell(starCell());
        if (!isNew && existingTask.getPriority() != null) {
            priorityCombo.setValue(existingTask.getPriority().stars());
        }

        // Deadline
        DatePicker deadlinePicker = new DatePicker(isNew ? null : existingTask.getDeadline());
        deadlinePicker.setPromptText("Deadline (optional)");
        deadlinePicker.setMaxWidth(Double.MAX_VALUE);

        ComboBox<Integer> reminderCombo = new ComboBox<>();
        reminderCombo.setMaxWidth(Double.MAX_VALUE);
        reminderCombo.getItems().addAll(null, 1, 3, 7, 30);
        reminderCombo.setCellFactory(lv -> reminderCell());
        reminderCombo.setButtonCell(reminderCell());
        reminderCombo.setValue(isNew ? null : existingTask.getRemindDaysBefore());
        // Nothing to count back from without a deadline.
        reminderCombo.disableProperty().bind(deadlinePicker.valueProperty().isNull());

        // Status (only when editing)
        ComboBox<TaskStatus> statusCombo = new ComboBox<>();
        statusCombo.setMaxWidth(Double.MAX_VALUE);
        statusCombo.getItems().addAll(TaskStatus.values());
        if (!isNew) {
            statusCombo.setValue(existingTask.getStatus());
        }

        // Recurring
        CheckBox recurringCheck = new CheckBox("Recurring task");
        TaskStyleUtils.fontBold(recurringCheck, 12);

        VBox recurringOptions = new VBox(8);
        recurringOptions.getStyleClass().add("form-subsection-info");
        recurringOptions.setVisible(false);
        recurringOptions.setManaged(false);

        Spinner<Integer> intervalSpinner = new Spinner<>(1, 4, 1);
        intervalSpinner.setPrefWidth(70);
        HBox intervalRow = new HBox(8, intervalSpinner, new Label("week(s)"));
        intervalRow.setAlignment(Pos.CENTER_LEFT);

        String[] dayLabels = {"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"};
        CheckBox[] dayBoxes = new CheckBox[7];
        HBox daysRow = new HBox(6);
        daysRow.setAlignment(Pos.CENTER_LEFT);
        for (int i = 0; i < 7; i++) {
            dayBoxes[i] = new CheckBox(dayLabels[i]);
            TaskStyleUtils.fontNormal(dayBoxes[i], 11);
            daysRow.getChildren().add(dayBoxes[i]);
        }

        DatePicker startDatePicker = new DatePicker(isNew ? today() : null);
        startDatePicker.setPromptText("Start date");
        startDatePicker.setMaxWidth(Double.MAX_VALUE);

        DatePicker recurrenceEndPicker = new DatePicker();
        recurrenceEndPicker.setPromptText("Never ends");
        recurrenceEndPicker.setMaxWidth(Double.MAX_VALUE);

        Label recurrenceEndHint = new Label("The last day this task repeats. Separate from the deadline, "
                + "which is when the task itself is due.");
        TaskStyleUtils.fontNormal(recurrenceEndHint, 10);
        TaskStyleUtils.textColor(recurrenceEndHint, TaskStyleUtils.COLOR_MUTED);
        recurrenceEndHint.setWrapText(true);

        recurringOptions.getChildren().addAll(new Label("Repeat every:"), intervalRow,
                new Label("On days:"), daysRow,
                new Label("Start date:"), startDatePicker,
                new Label("Repeat until:"), recurrenceEndPicker, recurrenceEndHint);

        Label deadlineHint = new Label("");
        TaskStyleUtils.fontNormal(deadlineHint, 10);
        TaskStyleUtils.textColor(deadlineHint, TaskStyleUtils.COLOR_MUTED);
        deadlineHint.setWrapText(true);
        deadlineHint.setVisible(false);
        deadlineHint.setManaged(false);

        Runnable updateDeadlineHint = () -> {
            String text = statusCombo.getValue() == TaskStatus.POSTPONED
                    ? "The deadline stays unchanged when you postpone work. It stays paused until you change "
                            + "its status or use Set resume date in the task's actions."
                    : recurringCheck.isSelected()
                        ? "The deadline is when this task is due. Use \"Repeat until\" below to stop the repetition."
                        : "";
            deadlineHint.setText(text);
            deadlineHint.setVisible(!text.isEmpty());
            deadlineHint.setManaged(!text.isEmpty());
        };
        recurringCheck.selectedProperty().addListener((obs, o, n) -> {
            recurringOptions.setVisible(n);
            recurringOptions.setManaged(n);
            updateDeadlineHint.run();
        });
        statusCombo.valueProperty().addListener((obs, o, n) -> updateDeadlineHint.run());
        updateDeadlineHint.run();

        // Pre-fill recurring pattern if editing
        if (!isNew && existingTask.isRecurring()) {
            recurringCheck.setSelected(true);
            try {
                String[] parts = existingTask.getRecurringPattern().split(":");
                intervalSpinner.getValueFactory().setValue(Integer.parseInt(parts[0]));
                Set<Integer> activeDays = Arrays.stream(parts[1].split(","))
                        .map(String::trim).map(Integer::parseInt).collect(Collectors.toSet());
                for (int i = 0; i < 7; i++) {
                    dayBoxes[i].setSelected(activeDays.contains(i + 1));
                }
            } catch (Exception ignored) { }
            if (existingTask.getStartDate() != null) {
                startDatePicker.setValue(existingTask.getStartDate());
            }
            if (existingTask.getRecurrenceEndDate() != null) {
                recurrenceEndPicker.setValue(existingTask.getRecurrenceEndDate());
            }
        }

        // Buttons
        Button saveBtn = new Button(isNew ? "Create Task" : "Save Changes");
        saveBtn.getStyleClass().addAll("btn-primary", "btn-modal");
        Button cancelBtn = new Button("Cancel");
        cancelBtn.getStyleClass().addAll("btn-cancel", "btn-modal");
        cancelBtn.setOnAction(e -> closeModal.run());

        saveBtn.setOnAction(e -> {
            String title = titleField.getText().trim();
            TaskCategory cat = catCombo.getValue();
            Integer prio = priorityCombo.getValue();
            if (title.isEmpty() || cat == null || prio == null) {
                showInlineError(form, "Title, category and priority are required.");
                return;
            }

            String recurPattern = "";
            if (recurringCheck.isSelected()) {
                StringBuilder days = new StringBuilder();
                for (int i = 0; i < 7; i++) {
                    if (dayBoxes[i].isSelected()) {
                        if (days.length() > 0) days.append(",");
                        days.append(i + 1);
                    }
                }
                if (days.length() == 0) {
                    showInlineError(form, "Select at least one day for the recurring schedule.");
                    return;
                }
                recurPattern = intervalSpinner.getValue() + ":" + days;
            }

            try {
                TaskStyleUtils.commitDatePicker(deadlinePicker);
                if (recurringCheck.isSelected()) {
                    TaskStyleUtils.commitDatePicker(startDatePicker);
                    TaskStyleUtils.commitDatePicker(recurrenceEndPicker);
                }
                Integer estimate = estimateField.getText().isBlank() ? null : Integer.valueOf(estimateField.getText().trim());
                if (estimate != null && estimate < 0) {
                    showInlineError(form, "Estimated hours must be a whole number, zero or greater.");
                    return;
                }
                String parentId = parentCombo.getValue() == null ? "" : parentCombo.getValue().getId();
                LocalDate startDate = recurringCheck.isSelected() ? startDatePicker.getValue() : null;
                LocalDate recurrenceEnd = recurringCheck.isSelected() ? recurrenceEndPicker.getValue() : null;
                if (isNew) {
                    Task newTask = new Task(null, title, descArea.getText().trim(),
                            cat.name(), new TaskPriority(prio),
                            deadlinePicker.getValue(), TaskStatus.OPEN, 0, recurPattern, startDate, recurrenceEnd);
                    newTask.setRemindDaysBefore(deadlinePicker.getValue() != null ? reminderCombo.getValue() : null);
                    newTask.setDoneCriteria(doneArea.getText());
                    newTask.setParentId(parentId);
                    newTask.setEstimatedHours(estimate);
                    newTask.setNotes(notesArea.getText());
                    taskService.addTask(newTask, linksEditor.links());
                } else {
                    TaskStatus requestedStatus = statusCombo.getValue() == existingTask.getStatus()
                            ? null : statusCombo.getValue();
                    if (requestedStatus == TaskStatus.COMPLETED) {
                        boolean parentChanged = !Objects.equals(nvl(existingTask.getParentId()), parentId);
                        boolean recurrenceChanged = !nvl(existingTask.getRecurringPattern()).equals(recurPattern)
                                || !Objects.equals(existingTask.getStartDate(), startDate)
                                || !Objects.equals(existingTask.getRecurrenceEndDate(), recurrenceEnd);
                        if (parentChanged || recurrenceChanged) {
                            showInlineError(form, "Save parent or recurrence changes before marking this task completed.");
                            return;
                        }
                        TaskUpdate updateWithoutCompletion = new TaskUpdate(title, descArea.getText().trim(),
                                cat.name(), new TaskPriority(prio),
                                deadlinePicker.getValue(), recurPattern, startDate, recurrenceEnd,
                                reminderSelection(deadlinePicker.getValue(), reminderCombo.getValue()),
                                doneArea.getText().trim(), parentId,
                                estimate == null ? TaskUpdate.CLEAR_ESTIMATE : estimate, notesArea.getText(),
                                linksEditor.links(), null);
                        taskCompletionFlow.updateAndCompleteTask(
                                existingTask,
                                title,
                                updateWithoutCompletion,
                                tasksByIdMap(),
                                () -> {
                                    closeModal.run();
                                    notifySuccess("Task completed.");
                                    refreshAfterMutation();
                                },
                                msg -> showInlineError(form, msg));
                        return;
                    }
                    TaskUpdate update = new TaskUpdate(title, descArea.getText().trim(),
                            cat.name(), new TaskPriority(prio),
                            deadlinePicker.getValue(), recurPattern, startDate, recurrenceEnd,
                            reminderSelection(deadlinePicker.getValue(), reminderCombo.getValue()),
                            doneArea.getText().trim(), parentId,
                            estimate == null ? TaskUpdate.CLEAR_ESTIMATE : estimate, notesArea.getText(),
                            linksEditor.links(), requestedStatus);
                    taskService.updateTask(existingTask, update);
                }
                closeModal.run();
                refreshAfterMutation();
            } catch (Exception ex) {
                showInlineError(form, ex instanceof NumberFormatException
                        ? "Estimated hours must be a whole number, zero or greater." : ex.getMessage());
            }
        });

        HBox btnRow = new HBox(10, cancelBtn, saveBtn);
        btnRow.setAlignment(Pos.CENTER_RIGHT);
        btnRow.setPadding(new Insets(8, 0, 0, 0));

        // Compact 2-column grid for short paired core fields
        GridPane coreGrid = new GridPane();
        coreGrid.setHgap(12);
        coreGrid.setVgap(6);
        ColumnConstraints leftCol = new ColumnConstraints();
        leftCol.setPercentWidth(50);
        ColumnConstraints rightCol = new ColumnConstraints();
        rightCol.setPercentWidth(50);
        coreGrid.getColumnConstraints().addAll(leftCol, rightCol);
        coreGrid.add(new VBox(4, new Label("Category:"), catCombo, newCatRow), 0, 0);
        coreGrid.add(new VBox(4, new Label("Priority:"), priorityCombo), 1, 0);
        coreGrid.add(new VBox(4, new Label("Deadline:"), deadlinePicker), 0, 1);
        if (!isNew) {
            coreGrid.add(new VBox(4, new Label("Status:"), statusCombo), 1, 1);
        } else {
            coreGrid.add(new VBox(4, new Label("Parent task:"), parentCombo), 1, 1);
        }

        // Collapsible Schedule section (recurrence, reminder, estimate, reschedule history)
        VBox scheduleContent = new VBox(8,
                new Label("Remind me:"), reminderCombo,
                new Label("Estimated hours:"), estimateField,
                recurringCheck, recurringOptions);
        scheduleContent.setPadding(new Insets(8));
        if (!isNew) {
            List<TaskReschedule> history = TaskReschedule.findByTaskId(existingTask.getId());
            if (!history.isEmpty()) {
                VBox historyBox = new VBox(3);
                Label historyTitle = new Label("Reschedule history:");
                TaskStyleUtils.fontBold(historyTitle, 12);
                historyBox.getChildren().add(historyTitle);
                for (TaskReschedule r : history) {
                    String from = r.getOldDeadline() != null ? r.getOldDeadline().toString() : "no deadline";
                    String when = r.getRescheduledAt() != null
                            ? " (changed " + r.getRescheduledAt().toLocalDate() + ")" : "";
                    Label row = new Label(from + " -> " + r.getNewDeadline() + when);
                    TaskStyleUtils.fontNormal(row, 11);
                    TaskStyleUtils.textColor(row, TaskStyleUtils.COLOR_MUTED);
                    historyBox.getChildren().add(row);
                }
                scheduleContent.getChildren().add(historyBox);
            }
        }
        TitledPane schedulePane = new TitledPane("Schedule & Estimate", scheduleContent);
        schedulePane.setAnimated(false);
        schedulePane.setExpanded(!isNew && (existingTask.isRecurring()
                || existingTask.getRemindDaysBefore() != null
                || existingTask.getEstimatedHours() != null));

        // Collapsible Notes & Done Criteria section
        VBox notesContent = new VBox(8,
                new Label("Description:"), descArea,
                new Label("Done when:"), doneArea,
                new Label("Notes (Markdown):"), notesArea, preview);
        notesContent.setPadding(new Insets(8));
        TitledPane notesPane = new TitledPane("Notes & Done Criteria", notesContent);
        notesPane.setAnimated(false);
        notesPane.setExpanded(!isNew && (!nvl(existingTask.getDescription()).isBlank()
                || !nvl(existingTask.getDoneCriteria()).isBlank()
                || !nvl(existingTask.getNotes()).isBlank()));

        // Collapsible Links section
        VBox linksContent = new VBox(8, new Label("Links (in display order):"), linksEditor);
        linksContent.setPadding(new Insets(8));
        int initialLinksCount = linksEditor.links().size();
        TitledPane linksPane = new TitledPane(
                initialLinksCount > 0 ? "Links (" + initialLinksCount + ")" : "Links", linksContent);
        linksPane.setAnimated(false);
        linksPane.setExpanded(initialLinksCount > 0);

        form.getChildren().addAll(formTitle, new Label("Title:"), titleField, coreGrid, deadlineHint);
        if (!isNew) {
            form.getChildren().addAll(new Label("Parent task:"), parentCombo);
        }
        form.getChildren().addAll(hierarchyHint, schedulePane, notesPane, linksPane, btnRow);

        ScrollPane wrapper = new ScrollPane(form);
        wrapper.setFitToWidth(true);
        wrapper.getStyleClass().add("transparent-bg");
        wrapper.setMaxWidth(580);
        wrapper.setMaxHeight(680);
        showModal.accept(wrapper);
    }

    /** Shows the error just above the form's buttons (always its last row) and scrolls them into view. */
    private void showInlineError(VBox form, String message) {
        // Remove existing error label if any
        form.getChildren().removeIf(n -> "error-label".equals(n.getUserData()));
        Label err = new Label(message);
        err.setGraphic(TaskStyleUtils.iconLabel("\u26A0", 12));
        err.setUserData("error-label");
        TaskStyleUtils.fontNormal(err, 12);
        TaskStyleUtils.textColor(err, TaskStyleUtils.COLOR_DANGER);
        err.setWrapText(true);
        form.getChildren().add(Math.max(0, form.getChildren().size() - 1), err);
        for (Node node = form.getParent(); node != null; node = node.getParent()) {
            if (node instanceof ScrollPane scroll) {
                scroll.setVvalue(scroll.getVmax());
                break;
            }
        }
    }

    /**
     * Quick reschedule for delayed/postponed tasks: one date picker, no full edit form.
     */
    private void showRescheduleDialog(Task task) {
        if (task.getStatus() == TaskStatus.POSTPONED) {
            if (modalManager != null) {
                showResumeDateModal(task);
            } else {
                resumeDateDialog(task).showAndWait();
            }
            return;
        }
        if (modalManager != null) {
            showRescheduleDueDateModal(task);
            return;
        }
        Dialog<LocalDate> dialog = new Dialog<>();
        dialog.setTitle("Reschedule Task");
        dialog.setHeaderText("Pick a new due date.");
        dialog.initOwner(this.getScene() != null ? this.getScene().getWindow() : null);

        DatePicker picker = new DatePicker(today().plusDays(1));
        picker.setMaxWidth(Double.MAX_VALUE);
        dialog.getDialogPane().setContent(picker);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        dialog.setResultConverter(bt -> bt == ButtonType.OK ? picker.getValue() : null);

        dialog.showAndWait().ifPresent(newDate -> {
            try {
                taskService.rescheduleTask(task, newDate);
                refreshData();
            } catch (Exception ex) {
                Alert err = new Alert(Alert.AlertType.ERROR, ex.getMessage(), ButtonType.OK);
                err.initOwner(this.getScene() != null ? this.getScene().getWindow() : null);
                err.showAndWait();
            }
        });
    }

    private void showRescheduleDueDateModal(Task task) {
        VBox card = new VBox(12);
        card.setPadding(new Insets(22));
        card.getStyleClass().add("modal-card");
        card.setMaxWidth(400);
        card.setMaxHeight(Region.USE_PREF_SIZE);

        Label title = new Label("Reschedule Task");
        TaskStyleUtils.fontBold(title, 17);
        Label subtitle = new Label("Pick a new due date for \"" + taskTitle(task) + "\".");
        subtitle.setWrapText(true);

        DatePicker picker = new DatePicker(today().plusDays(1));
        picker.setMaxWidth(Double.MAX_VALUE);

        Label error = new Label();
        error.setWrapText(true);
        error.setVisible(false);
        error.setManaged(false);
        TaskStyleUtils.textColor(error, TaskStyleUtils.COLOR_DANGER);

        Button cancelBtn = new Button("Cancel");
        cancelBtn.getStyleClass().addAll("btn-cancel", "btn-modal");
        cancelBtn.setOnAction(e -> modalManager.closeTop());

        Button saveBtn = new Button("Save");
        saveBtn.getStyleClass().addAll("btn-primary", "btn-modal");
        saveBtn.setDefaultButton(true);
        saveBtn.setOnAction(e -> {
            try {
                picker.commitValue();
                taskService.rescheduleTask(task, picker.getValue());
                modalManager.closeTop();
                notifySuccess("Task rescheduled.");
                refreshAfterMutation();
            } catch (Exception ex) {
                error.setText(ex.getMessage() != null ? ex.getMessage() : "Could not reschedule task.");
                error.setVisible(true);
                error.setManaged(true);
            }
        });

        HBox buttons = new HBox(10, cancelBtn, saveBtn);
        buttons.setAlignment(Pos.CENTER_RIGHT);
        card.getChildren().addAll(title, subtitle, picker, error, buttons);
        modalManager.show(card, picker, modalManager::closeTop, false);
    }

    private void showResumeDateModal(Task task) {
        VBox card = new VBox(12);
        card.setPadding(new Insets(22));
        card.getStyleClass().add("modal-card");
        card.setMaxWidth(420);
        card.setMaxHeight(Region.USE_PREF_SIZE);

        Label title = new Label("Set resume date");
        TaskStyleUtils.fontBold(title, 17);
        Label subtitle = new Label("When should this task return?");
        TaskStyleUtils.textColor(subtitle, TaskStyleUtils.COLOR_MUTED);

        DatePicker picker = new DatePicker(task.getResumeOn());
        picker.setPromptText("Resume manually");
        picker.setMaxWidth(Double.MAX_VALUE);

        Button clear = new Button("Clear date");
        clear.getStyleClass().addAll("btn-gray", "btn-small");
        clear.setOnAction(event -> {
            picker.setValue(null);
            picker.getEditor().clear();
        });

        Label hint = new Label("Leave the date empty to keep this task postponed until you change its status. "
                + "Choosing a resume date does not change its deadline.");
        hint.setWrapText(true);
        hint.setMinHeight(Region.USE_PREF_SIZE);

        Label error = new Label();
        error.setWrapText(true);
        error.setMinHeight(Region.USE_PREF_SIZE);
        error.setVisible(false);
        error.setManaged(false);
        TaskStyleUtils.textColor(error, TaskStyleUtils.COLOR_DANGER);

        Button cancelBtn = new Button("Cancel");
        cancelBtn.getStyleClass().addAll("btn-cancel", "btn-modal");
        cancelBtn.setOnAction(e -> modalManager.closeTop());

        Button saveBtn = new Button("Save");
        saveBtn.getStyleClass().addAll("btn-primary", "btn-modal");
        saveBtn.setDefaultButton(true);
        saveBtn.setOnAction(e -> {
            try {
                picker.commitValue();
                taskService.setTaskResumeDate(task, picker.getValue());
                modalManager.closeTop();
                notifySuccess("Resume date updated.");
                refreshAfterMutation();
            } catch (Exception ex) {
                error.setText(ex.getMessage() == null ? "Could not save the resume date. Try again." : ex.getMessage());
                error.setVisible(true);
                error.setManaged(true);
            }
        });

        HBox buttons = new HBox(10, cancelBtn, saveBtn);
        buttons.setAlignment(Pos.CENTER_RIGHT);
        card.getChildren().addAll(title, subtitle, picker, clear, hint, error, buttons);
        modalManager.show(card, picker, modalManager::closeTop, false);
    }

    /** Package-visible for exercising the actual save and validation flow. */
    Dialog<ButtonType> resumeDateDialog(final Task task) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("Set resume date");
        dialog.setHeaderText("When should this task return?");
        if (getScene() != null) {
            dialog.initOwner(getScene().getWindow());
        }
        DatePicker picker = new DatePicker(task.getResumeOn());
        picker.setPromptText("Resume manually");
        picker.setMaxWidth(Double.MAX_VALUE);
        Button clear = new Button("Clear date");
        clear.getStyleClass().addAll("btn-gray", "btn-small");
        clear.setOnAction(event -> {
            picker.setValue(null);
            picker.getEditor().clear();
        });
        Label hint = new Label("Leave the date empty to keep this task postponed until you change its status. "
                + "Choosing a resume date does not change its deadline.");
        hint.setWrapText(true);
        hint.setMinHeight(Region.USE_PREF_SIZE);
        Label error = new Label();
        error.setWrapText(true);
        error.setMinHeight(Region.USE_PREF_SIZE);
        error.setVisible(false);
        error.setManaged(false);
        TaskStyleUtils.textColor(error, TaskStyleUtils.COLOR_DANGER);
        VBox content = new VBox(12, picker, clear, hint, error);
        content.setPrefWidth(360);
        dialog.getDialogPane().setContent(content);
        ButtonType save = new ButtonType("Save", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.CANCEL, save);
        dialog.getDialogPane().lookupButton(save).getStyleClass().add("btn-primary");
        dialog.getDialogPane().lookupButton(ButtonType.CANCEL).getStyleClass().add("btn-cancel");
        dialog.getDialogPane().lookupButton(save).addEventFilter(javafx.event.ActionEvent.ACTION, event -> {
            try {
                picker.commitValue();
                taskService.setTaskResumeDate(task, picker.getValue());
            } catch (Exception ex) {
                error.setText(ex.getMessage() == null ? "Could not save the resume date. Try again." : ex.getMessage());
                error.setVisible(true);
                error.setManaged(true);
                event.consume();
            }
        });
        dialog.setOnHidden(event -> {
            if (dialog.getResult() == save) {
                refreshData();
            }
        });
        return dialog;
    }

    // ──────────────────────────────────────────────
    // HELPERS
    // ──────────────────────────────────────────────

    private static String nvl(String s) {
        return s != null ? s : "";
    }

    /**
     * Translates the reminder combo into a TaskUpdate value. A cleared
     * selection has to travel as {@link TaskUpdate#CLEAR_REMINDER}, because
     * null on that record means "leave the existing reminder alone".
     */
    private static Integer reminderSelection(LocalDate deadline, Integer selected) {
        if (deadline == null || selected == null) {
            return TaskUpdate.CLEAR_REMINDER;
        }
        return selected;
    }

    /** Renders the reminder offset as plain English; null means no reminder. */
    private ListCell<Integer> reminderCell() {
        return new ListCell<>() {
            @Override
            protected void updateItem(Integer days, boolean empty) {
                super.updateItem(days, empty);
                if (empty || days == null) {
                    setText("No reminder");
                } else if (days == 1) {
                    setText("1 day before the deadline");
                } else if (days == 7) {
                    setText("1 week before the deadline");
                } else if (days == 30) {
                    setText("1 month before the deadline");
                } else {
                    setText(days + " days before the deadline");
                }
            }
        };
    }

    private ListCell<Task> parentCell() {
        return new ListCell<>() {
            @Override
            protected void updateItem(Task item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty ? null : item == null ? "None (standalone task)" : item.getTitle());
            }
        };
    }

    private ListCell<Integer> starCell() {
        return new ListCell<>() {
            @Override
            protected void updateItem(Integer item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                } else {
                    setText(new TaskPriority(item).toString() + " (" + item + " star" + (item == 1 ? "" : "s") + ")");
                }
            }
        };
    }

    // ──────────────────────────────────────────────
    // RefreshablePanel
    // ──────────────────────────────────────────────

    private void refreshAfterMutation() {
        appNavigator.notifyDataChanged();
        refreshData();
    }

    public void refreshData() {
        try {
            tasks = taskService.getTasks();
            String previous = categoryFilter.getValue();
            refreshingCategories = true;
            try {
                categoryFilter.getItems().setAll("All");
                categoryFilter.getItems().addAll(categoryService.getCategories().stream().map(TaskCategory::name).toList());
                categoryFilter.setValue(categoryFilter.getItems().contains(previous) ? previous : "All");
            } finally {
                refreshingCategories = false;
            }
            rebuildTaskList();
            renderSelectedTask();
        } catch (Exception ex) {
            tasks = List.of();
            taskList.getChildren().clear();
            taskDetails.getChildren().clear();
            taskRows.clear();
            taskChecks.clear();
            checkedIds.clear();
            updateBulkSelection();
            Label error = detailLabel("Could not load tasks: " + ex.getMessage());
            TaskStyleUtils.textColor(error, TaskStyleUtils.COLOR_DANGER);
            Button retry = new Button("Retry");
            retry.setOnAction(e -> refreshData());
            taskList.getChildren().addAll(error, retry);
        }
    }

    @Override
    public void saveLayoutPreferences() {
        if (uiPreferences != null && mainSplitPane != null && !mainSplitPane.getDividers().isEmpty()) {
            double pos = mainSplitPane.getDividers().getFirst().getPosition();
            if (Double.isFinite(pos) && pos > 0.05 && pos < 0.95) {
                uiPreferences.setDividerPosition(UiPreferences.DIVIDER_TASKS, pos);
            }
        }
    }

    @Override
    public Node getView() {
        return this;
    }

    @Override
    public void updateDisplay() {
        refreshData();
    }

    @Override
    public void onNewAction() {
        showTaskForm(null);
    }

    @Override
    public void onSearchAction() {
        if (searchField != null) {
            searchField.requestFocus();
            searchField.selectAll();
        }
    }
}
