package com.studysync.presentation.ui;

import com.studysync.domain.entity.StudyGoal;
import com.studysync.domain.entity.StudySession;
import com.studysync.domain.entity.Task;
import com.studysync.domain.service.CategoryService;
import com.studysync.domain.service.DateTimeService;
import com.studysync.domain.service.ScoringService;
import com.studysync.domain.service.StudyService;
import com.studysync.domain.service.TaskService;
import com.studysync.integration.drive.GoogleDriveService;
import com.studysync.presentation.ui.components.CalendarViewPanel;
import com.studysync.presentation.ui.components.ProfileViewPanel;
import com.studysync.presentation.ui.components.RefreshablePanel;
import com.studysync.presentation.ui.components.ReflectionDiaryPanel;
import com.studysync.presentation.ui.components.StudyPlannerPanel;
import com.studysync.presentation.ui.components.TaskManagementPanel;
import com.studysync.presentation.ui.components.TaskStyleUtils;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

@Component
@DependsOn("activeRecordConfig")
public class StudySyncUI {

    private static final Logger logger = LoggerFactory.getLogger(StudySyncUI.class);
    private static final double DEFAULT_WINDOW_WIDTH = 1200;
    private static final double DEFAULT_WINDOW_HEIGHT = 800;

    /** User choice when closing the application while a study session is active. */
    public enum ActiveSessionCloseChoice {
        STOP_AND_FINISH,
        KEEP_RUNNING,
        CANCEL
    }

    private final TaskService taskService;
    private final CategoryService categoryService;
    private final StudyService studyService;
    private final DateTimeService dateTimeService;
    private final ScoringService scoringService;
    private final GoogleDriveService googleDriveService;
    private final Executor uiExecutor;
    private final UiPreferences uiPreferences;
    private final ThemeManager themeManager;

    /** Holds only initialized tabs so hidden tabs never query H2 until first selected. */
    private Map<Tab, RefreshablePanel> panelMap = new LinkedHashMap<>();
    private Map<Tab, Supplier<RefreshablePanel>> panelFactories = Map.of();
    private final Map<String, Tab> tabsById = new LinkedHashMap<>();
    private final Map<Tab, String> tabIds = new LinkedHashMap<>();
    private Stage primaryStage;
    private Runnable onStagedDownloadRestart;
    private TabPane tabPane;
    private BorderPane mainLayout;
    private StackPane overlayLayer;
    private ModalManager modalManager;
    private ToastHost toastHost;
    private AppNavigator appNavigator = AppNavigator.noOp();
    private boolean suppressNextTabRefresh;
    private boolean restoringTabSelection;
    private boolean endSessionCloseInProgress;
    private Button syncStatusBadge;
    private Button themeToggleButton;
    private HBox activeSessionPill;
    private Button activeSessionJumpBtn;
    private Timeline headerSessionTimer;
    private StudySession headerActiveSession;
    private String cachedHeaderSessionId;
    private String cachedHeaderLinkSummary;
    private String lastHeaderSessionLabel;
    private Stage profileStage;
    private ProfileViewPanel profilePanel;
    private double lastNormalWidth = DEFAULT_WINDOW_WIDTH;
    private double lastNormalHeight = DEFAULT_WINDOW_HEIGHT;
    private Double lastNormalX;
    private Double lastNormalY;
    /** Bumped on every badge update; stale async checks compare against it. FX thread only. */
    private int syncBadgeGeneration;
    /** Deferred startup maintenance runs once, even if sync is checked repeatedly. FX thread only. */
    private boolean startupMaintenanceComplete;

    public StudySyncUI(TaskService taskService,
                       CategoryService categoryService,
                       StudyService studyService,
                       DateTimeService dateTimeService,
                       ScoringService scoringService,
                       GoogleDriveService googleDriveService) {
        this(taskService, categoryService, studyService, dateTimeService, scoringService,
                googleDriveService, UiExecutor.shared(), UiPreferences.inMemory(), null);
    }

    @Autowired
    public StudySyncUI(TaskService taskService,
                       CategoryService categoryService,
                       StudyService studyService,
                       DateTimeService dateTimeService,
                       ScoringService scoringService,
                       GoogleDriveService googleDriveService,
                       UiExecutor uiExecutor,
                       UiPreferences uiPreferences,
                       ThemeManager themeManager) {
        this(taskService, categoryService, studyService, dateTimeService, scoringService,
                googleDriveService, (Executor) Objects.requireNonNull(uiExecutor, "uiExecutor"),
                uiPreferences, themeManager);
    }

    StudySyncUI(TaskService taskService,
                CategoryService categoryService,
                StudyService studyService,
                DateTimeService dateTimeService,
                ScoringService scoringService,
                GoogleDriveService googleDriveService,
                Executor uiExecutor) {
        this(taskService, categoryService, studyService, dateTimeService, scoringService,
                googleDriveService, uiExecutor, UiPreferences.inMemory(), null);
    }

    StudySyncUI(TaskService taskService,
                CategoryService categoryService,
                StudyService studyService,
                DateTimeService dateTimeService,
                ScoringService scoringService,
                GoogleDriveService googleDriveService,
                Executor uiExecutor,
                UiPreferences uiPreferences,
                ThemeManager themeManager) {
        this.taskService = Objects.requireNonNull(taskService, "taskService");
        this.categoryService = Objects.requireNonNull(categoryService, "categoryService");
        this.studyService = Objects.requireNonNull(studyService, "studyService");
        this.dateTimeService = Objects.requireNonNull(dateTimeService, "dateTimeService");
        this.scoringService = Objects.requireNonNull(scoringService, "scoringService");
        this.googleDriveService = Objects.requireNonNull(googleDriveService, "googleDriveService");
        this.uiExecutor = Objects.requireNonNull(uiExecutor, "uiExecutor");
        this.uiPreferences = uiPreferences != null ? uiPreferences : UiPreferences.inMemory();
        this.themeManager = themeManager != null ? themeManager : new ThemeManager(this.uiPreferences);
    }

    public void setOnStagedDownloadRestart(Runnable onStagedDownloadRestart) {
        this.onStagedDownloadRestart = onStagedDownloadRestart;
    }

    public void start(Stage primaryStage, javafx.application.HostServices hostServices) {
        this.primaryStage = primaryStage;
        // Building the initial panel reads goals; runStartupMaintenance releases the sweep.
        studyService.holdOverdueSweep();
        panelMap = new LinkedHashMap<>();
        tabsById.clear();
        tabIds.clear();

        mainLayout = new BorderPane();
        overlayLayer = new StackPane();
        modalManager = new ModalManager(overlayLayer, mainLayout);
        toastHost = new ToastHost();
        appNavigator = new AppNavigator(
                this::openTaskInTasksTab,
                this::openDateInPlannerTab,
                this::openDateInDiaryTab,
                this::handleDataChanged,
                this::handleExternalSessionDeleted);

        Map<Tab, Supplier<RefreshablePanel>> factories = new LinkedHashMap<>();

        Tab calendarTab = registerTab(UiPreferences.TAB_CALENDAR, "Calendar View", "\u25A6");
        factories.put(calendarTab, () -> new CalendarViewPanel(this.studyService, this.taskService,
                this.scoringService, this.dateTimeService, this.uiExecutor,
                this.modalManager, this.toastHost, this.uiPreferences, this.appNavigator, false));

        Tab plannerTab = registerTab(UiPreferences.TAB_PLANNER, "Study Planner", "\u270E");
        factories.put(plannerTab, () -> new StudyPlannerPanel(this.studyService, this.dateTimeService,
                this.taskService, this::showModal, this::closeModal,
                this.modalManager, this.toastHost, this::refreshActiveSessionPill,
                this.uiPreferences, this.appNavigator, false));

        Tab reflectionTab = registerTab(UiPreferences.TAB_DIARY, "Reflection Diary", "\u2605");
        factories.put(reflectionTab, () -> new ReflectionDiaryPanel(this.studyService, this.dateTimeService,
                url -> {
                    if (hostServices != null) {
                        hostServices.showDocument(url);
                    }
                }, this.uiExecutor, this.modalManager, this.toastHost, this.appNavigator, false));

        Tab tasksTab = registerTab(UiPreferences.TAB_TASKS, "Tasks", "\u2611");
        factories.put(tasksTab, () -> new TaskManagementPanel(this.taskService, this.categoryService,
                this.studyService, this.dateTimeService, hostServices, this::showModal, this::closeModal,
                this.modalManager, this.toastHost, this.uiPreferences, this.appNavigator, false));

        panelFactories = factories;

        this.tabPane = new TabPane();
        tabPane.getStyleClass().add("main-tabs");
        tabPane.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        restoreTabOrder();
        // Eagerly attach only the initially visible tab; hidden tabs initialize on first selection.
        ensureTabInitialized(tabPane.getSelectionModel().getSelectedItem());
        Platform.runLater(this::setupTabReordering);

        tabPane.getSelectionModel().selectedItemProperty().addListener((obs, oldTab, newTab) -> {
            if (restoringTabSelection || newTab == null) {
                return;
            }
            RefreshablePanel previousPanel = panelMap.get(oldTab);
            if (previousPanel != null && !flushPanel(previousPanel)) {
                restoringTabSelection = true;
                try {
                    tabPane.getSelectionModel().select(oldTab);
                } finally {
                    restoringTabSelection = false;
                }
                toastHost.error("Could not save your edits. Please retry before switching tabs.");
                return;
            }
            RefreshablePanel panel = ensureTabInitialized(newTab);
            if (panel != null && !suppressNextTabRefresh) {
                panel.updateDisplay();
            }
        });
        // Panels date what they show (today, overdue); redraw the open one when the day changes.
        dateTimeService.addDateChangeListener(date -> refreshSelectedPanel());

        HBox header = createHeader();
        mainLayout.setTop(header);
        mainLayout.setCenter(tabPane);

        StackPane rootDataPane = new StackPane();
        rootDataPane.getChildren().addAll(mainLayout, overlayLayer, toastHost);
        StackPane.setAlignment(toastHost, Pos.BOTTOM_RIGHT);

        UiPreferences.WindowBounds bounds = uiPreferences.getWindowBounds(DEFAULT_WINDOW_WIDTH, DEFAULT_WINDOW_HEIGHT);
        lastNormalWidth = bounds.width();
        lastNormalHeight = bounds.height();
        lastNormalX = bounds.x();
        lastNormalY = bounds.y();

        Scene scene = new Scene(rootDataPane, bounds.width(), bounds.height());
        themeManager.registerScene(scene);
        modalManager.attachToScene(scene);
        installGlobalShortcuts(scene);

        primaryStage.setTitle("StudySync");
        try (var iconStream = getClass().getResourceAsStream("/icon.png")) {
            if (iconStream != null) {
                primaryStage.getIcons().add(new Image(iconStream));
            } else {
                logger.warn("Application icon not found in resources");
            }
        } catch (Exception e) {
            logger.warn("Failed to load application icon: {}", e.getMessage());
        }

        primaryStage.setScene(scene);
        primaryStage.setWidth(bounds.width());
        primaryStage.setHeight(bounds.height());
        primaryStage.setMinWidth(900);
        primaryStage.setMinHeight(600);
        if (bounds.x() != null && bounds.y() != null && isPointVisibleOnScreen(bounds.x(), bounds.y())) {
            primaryStage.setX(bounds.x());
            primaryStage.setY(bounds.y());
        } else {
            primaryStage.centerOnScreen();
        }
        primaryStage.setMaximized(bounds.maximized());
        trackWindowBounds(primaryStage);
        primaryStage.show();

        refreshActiveSessionPill();
        resolveDriveSyncOnStartup();
        // When Drive is disabled/signed out, resolveDriveSyncOnStartup() already ran maintenance
        // and refreshed the active tab once; only kick off an initial refresh if maintenance is async/deferred.
        if (!startupMaintenanceComplete) {
            refreshSelectedPanel();
        }
    }

    private Tab registerTab(String id, String title, String icon) {
        Tab tab = new Tab(title);
        tab.setGraphic(TaskStyleUtils.iconLabel(icon, 14));
        tabsById.put(id, tab);
        tabIds.put(tab, id);
        return tab;
    }

    private void trackWindowBounds(Stage stage) {
        stage.widthProperty().addListener((obs, oldW, newW) -> {
            if (!stage.isMaximized() && newW != null && newW.doubleValue() >= 900) {
                lastNormalWidth = newW.doubleValue();
            }
        });
        stage.heightProperty().addListener((obs, oldH, newH) -> {
            if (!stage.isMaximized() && newH != null && newH.doubleValue() >= 600) {
                lastNormalHeight = newH.doubleValue();
            }
        });
        stage.xProperty().addListener((obs, oldX, newX) -> {
            if (!stage.isMaximized() && newX != null && Double.isFinite(newX.doubleValue())) {
                lastNormalX = newX.doubleValue();
            }
        });
        stage.yProperty().addListener((obs, oldY, newY) -> {
            if (!stage.isMaximized() && newY != null && Double.isFinite(newY.doubleValue())) {
                lastNormalY = newY.doubleValue();
            }
        });
    }

    private static boolean isPointVisibleOnScreen(double x, double y) {
        for (Screen screen : Screen.getScreens()) {
            Rectangle2D visual = screen.getVisualBounds();
            if (x >= visual.getMinX() - 100 && x <= visual.getMaxX() - 100
                    && y >= visual.getMinY() - 50 && y <= visual.getMaxY() - 50) {
                return true;
            }
        }
        return false;
    }

    /** Persists window bounds, maximized state, and split-pane layout ratios to {@link UiPreferences}. */
    public void saveWindowState(Stage stage) {
        for (RefreshablePanel panel : panelMap.values()) {
            try {
                panel.saveLayoutPreferences();
            } catch (RuntimeException ex) {
                logger.warn("Failed to save layout preferences for {}", panel.getClass().getSimpleName(), ex);
            }
        }
        if (stage == null) {
            return;
        }
        boolean maximized = stage.isMaximized();
        double width = maximized ? lastNormalWidth : stage.getWidth();
        double height = maximized ? lastNormalHeight : stage.getHeight();
        Double x = maximized ? lastNormalX : stage.getX();
        Double y = maximized ? lastNormalY : stage.getY();
        uiPreferences.setWindowBounds(width, height, x, y, maximized);
    }

    public void styleDialogPane(DialogPane pane) {
        themeManager.styleDialogPane(pane);
    }

    public ModalManager getModalManager() {
        return modalManager;
    }

    public ToastHost getToastHost() {
        return toastHost;
    }

    public ThemeManager getThemeManager() {
        return themeManager;
    }

    private RefreshablePanel ensureTabInitialized(Tab tab) {
        if (tab == null) {
            return null;
        }
        RefreshablePanel existing = panelMap.get(tab);
        if (existing != null) {
            return existing;
        }
        Supplier<RefreshablePanel> factory = panelFactories.get(tab);
        if (factory == null) {
            return null;
        }
        RefreshablePanel created = factory.get();
        panelMap.put(tab, created);
        tab.setContent(created.getView());
        return created;
    }

    private void refreshSelectedPanel() {
        Tab selectedTab = tabPane.getSelectionModel().getSelectedItem();
        RefreshablePanel panel = ensureTabInitialized(selectedTab);
        if (panel != null) {
            panel.updateDisplay();
        }
    }

    private void restoreTabOrder() {
        tabPane.getTabs().clear();
        for (String id : uiPreferences.getTabOrder()) {
            Tab tab = tabsById.get(id);
            if (tab != null) {
                tabPane.getTabs().add(tab);
            }
        }
        for (Tab tab : panelFactories.keySet()) {
            if (!tabPane.getTabs().contains(tab)) {
                tabPane.getTabs().add(tab);
            }
        }
    }

    private void persistTabOrder() {
        List<String> order = new ArrayList<>();
        for (Tab tab : tabPane.getTabs()) {
            String id = tabIds.get(tab);
            if (id != null) {
                order.add(id);
            }
        }
        uiPreferences.setTabOrder(order);
    }

    private void setupTabReordering() {
        tabPane.setOnKeyPressed((KeyEvent event) -> {
            if (modalManager != null && modalManager.isOpen()) {
                return;
            }
            if (tabPane.getScene() != null && tabPane.getScene().getFocusOwner() instanceof TextInputControl) {
                return;
            }
            Tab selectedTab = tabPane.getSelectionModel().getSelectedItem();
            if (selectedTab == null || !event.isControlDown()) {
                return;
            }

            int currentIndex = tabPane.getTabs().indexOf(selectedTab);
            int newIndex = -1;
            if (event.getCode() == KeyCode.LEFT && currentIndex > 0) {
                newIndex = currentIndex - 1;
            } else if (event.getCode() == KeyCode.RIGHT && currentIndex < tabPane.getTabs().size() - 1) {
                newIndex = currentIndex + 1;
            }

            if (newIndex != -1) {
                // Move the neighbour so the active editor stays selected throughout.
                Tab neighbour = tabPane.getTabs().remove(newIndex);
                tabPane.getTabs().add(currentIndex, neighbour);
                persistTabOrder();
                event.consume();
            }
        });
    }

    private void installGlobalShortcuts(Scene scene) {
        scene.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (modalManager != null && modalManager.isOpen()) {
                return;
            }
            if (!event.isShortcutDown() && !event.isControlDown()) {
                return;
            }
            if (event.isAltDown() || event.isShiftDown()) {
                return;
            }
            KeyCode code = event.getCode();
            if (code == KeyCode.DIGIT1 || code == KeyCode.NUMPAD1) {
                selectVisualTab(0);
                event.consume();
            } else if (code == KeyCode.DIGIT2 || code == KeyCode.NUMPAD2) {
                selectVisualTab(1);
                event.consume();
            } else if (code == KeyCode.DIGIT3 || code == KeyCode.NUMPAD3) {
                selectVisualTab(2);
                event.consume();
            } else if (code == KeyCode.DIGIT4 || code == KeyCode.NUMPAD4) {
                selectVisualTab(3);
                event.consume();
            } else if (code == KeyCode.P) {
                showProfileWindow();
                event.consume();
            } else if (code == KeyCode.N) {
                RefreshablePanel panel = ensureTabInitialized(tabPane.getSelectionModel().getSelectedItem());
                if (panel != null) {
                    panel.onNewAction();
                }
                event.consume();
            } else if (code == KeyCode.F) {
                RefreshablePanel panel = ensureTabInitialized(tabPane.getSelectionModel().getSelectedItem());
                if (panel != null) {
                    panel.onSearchAction();
                }
                event.consume();
            }
        });
    }

    private void selectVisualTab(int index) {
        if (tabPane != null && index >= 0 && index < tabPane.getTabs().size()) {
            tabPane.getSelectionModel().select(index);
        }
    }

    private HBox createHeader() {
        HBox header = new HBox(10);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("app-header");

        Label appTitle = new Label("StudySync");
        appTitle.getStyleClass().add("app-header-title");
        TaskStyleUtils.fontBold(appTitle, 20);
        TaskStyleUtils.textColor(appTitle, "#ffffff");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        activeSessionPill = createActiveSessionPill();

        syncStatusBadge = new Button();
        syncStatusBadge.getStyleClass().add("header-pill");
        syncStatusBadge.setTooltip(new Tooltip(
                "Shows whether this device or Google Drive holds the most up-to-date database. Click to re-check."));
        syncStatusBadge.setOnAction(e -> refreshSyncStatusBadge());
        setSyncBadgeVisible(false);

        themeToggleButton = new Button();
        themeToggleButton.getStyleClass().add("header-btn");
        themeToggleButton.setAccessibleText("Switch application theme");
        themeToggleButton.setOnAction(e -> themeManager.cycleThemeMode());
        updateThemeToggleButton(themeManager.getThemeMode());
        themeManager.themeModeProperty().addListener((obs, oldMode, newMode) -> updateThemeToggleButton(newMode));

        Button profileButton = new Button("Profile");
        profileButton.setGraphic(TaskStyleUtils.iconLabel("\u263B", 14));
        profileButton.getStyleClass().add("header-btn");
        profileButton.setTooltip(new Tooltip("Profile & Analytics (Ctrl+P)"));
        profileButton.setOnAction(e -> showProfileWindow());

        header.getChildren().addAll(appTitle, spacer, activeSessionPill, syncStatusBadge,
                themeToggleButton, profileButton);
        return header;
    }

    private HBox createActiveSessionPill() {
        activeSessionJumpBtn = new Button();
        activeSessionJumpBtn.getStyleClass().add("header-session-jump");
        activeSessionJumpBtn.setAccessibleText("Jump to active study session");
        activeSessionJumpBtn.setOnAction(e -> jumpToActiveSession());

        Button stopBtn = new Button("Stop");
        stopBtn.getStyleClass().add("header-session-stop");
        stopBtn.setAccessibleText("Stop active study session");
        stopBtn.setOnAction(e -> stopActiveSessionFromHeader(null, null));

        HBox pill = new HBox(6, activeSessionJumpBtn, stopBtn);
        pill.setAlignment(Pos.CENTER_LEFT);
        pill.getStyleClass().add("header-session-pill");
        pill.setVisible(false);
        pill.setManaged(false);
        return pill;
    }

    private void updateThemeToggleButton(UiPreferences.ThemeMode mode) {
        if (themeToggleButton == null) {
            return;
        }
        UiPreferences.ThemeMode effective = mode != null ? mode : UiPreferences.ThemeMode.SYSTEM;
        String icon = switch (effective) {
            case SYSTEM -> "\u25D0";
            case LIGHT -> "\u2600";
            case DARK -> "\u263E";
        };
        themeToggleButton.setGraphic(TaskStyleUtils.iconLabel(icon, 13));
        themeToggleButton.setText(effective.getDisplayName());
        themeToggleButton.setTooltip(new Tooltip("Theme: " + effective.getDisplayName() + " (click to cycle)"));
    }

    /** Refreshes the persistent header active-session pill from {@link StudyService#getActiveSession()}. */
    public void refreshActiveSessionPill() {
        if (activeSessionPill == null) {
            return;
        }
        StudySession active = studyService.getActiveSession().filter(StudySession::isActive).orElse(null);
        headerActiveSession = active;
        boolean visible = active != null;
        activeSessionPill.setVisible(visible);
        activeSessionPill.setManaged(visible);
        if (!visible) {
            cachedHeaderSessionId = null;
            cachedHeaderLinkSummary = null;
            lastHeaderSessionLabel = null;
            stopHeaderSessionTimer();
            return;
        }
        cachedHeaderSessionId = active.getId();
        cachedHeaderLinkSummary = resolveSessionLinkSummary(active);
        updateHeaderSessionText();
        ensureHeaderSessionTimerRunning();
    }

    private void ensureHeaderSessionTimerRunning() {
        if (headerSessionTimer != null) {
            return;
        }
        headerSessionTimer = new Timeline(new KeyFrame(Duration.seconds(1), e -> updateHeaderSessionText()));
        headerSessionTimer.setCycleCount(Timeline.INDEFINITE);
        headerSessionTimer.play();
    }

    private void stopHeaderSessionTimer() {
        if (headerSessionTimer != null) {
            headerSessionTimer.stop();
            headerSessionTimer = null;
        }
    }

    private void updateHeaderSessionText() {
        if (headerActiveSession == null || !headerActiveSession.isActive()) {
            refreshActiveSessionPill();
            return;
        }
        headerActiveSession.updateRealTimeProgress();
        int elapsed = headerActiveSession.getCurrentElapsedMinutes();
        int hours = elapsed / 60;
        int minutes = elapsed % 60;
        String elapsedText = hours > 0 ? String.format("%dh %02dm", hours, minutes) : minutes + "m";
        if (!Objects.equals(cachedHeaderSessionId, headerActiveSession.getId())) {
            cachedHeaderSessionId = headerActiveSession.getId();
            cachedHeaderLinkSummary = resolveSessionLinkSummary(headerActiveSession);
        }
        String linkSummary = cachedHeaderLinkSummary;
        String truncatedLink = truncateLink(linkSummary, 28);
        String label = truncatedLink != null
                ? "\u231A " + elapsedText + " · " + truncatedLink
                : "\u231A Session " + elapsedText;
        if (!label.equals(lastHeaderSessionLabel)) {
            activeSessionJumpBtn.setText(label);
            String tooltipText = linkSummary != null
                    ? "Active session (" + elapsedText + "): " + linkSummary + " — click to open live notes"
                    : "Active study session (" + elapsedText + ") — click to open live notes";
            activeSessionJumpBtn.setTooltip(new Tooltip(tooltipText));
            lastHeaderSessionLabel = label;
        }
    }

    private static String resolveSessionLinkSummary(StudySession session) {
        String goalText = session.getGoalId() != null
                ? StudyGoal.findById(session.getGoalId()).map(StudyGoal::getDescription).orElse(null)
                : null;
        String taskText = session.getTaskId() != null
                ? Task.findById(session.getTaskId()).map(Task::getTitle).orElse(null)
                : null;
        if (taskText != null && !taskText.isBlank() && goalText != null && !goalText.isBlank()) {
            return taskText.trim() + " · " + goalText.trim();
        }
        if (goalText != null && !goalText.isBlank()) {
            return goalText.trim();
        }
        if (taskText != null && !taskText.isBlank()) {
            return taskText.trim();
        }
        return null;
    }

    private static String truncateLink(String text, int maxCodePoints) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String singleLine = text.replaceAll("\\s+", " ").trim();
        if (singleLine.codePointCount(0, singleLine.length()) <= maxCodePoints) {
            return singleLine;
        }
        return singleLine.substring(0, singleLine.offsetByCodePoints(0, maxCodePoints - 1)) + "\u2026";
    }

    private void jumpToActiveSession() {
        StudyPlannerPanel planner = selectAndGetPlanner();
        if (planner != null) {
            planner.focusLiveSessionNotes();
        }
    }

    private void stopActiveSessionFromHeader(Runnable onEnded, Runnable onCancelled) {
        StudyPlannerPanel planner = selectAndGetPlanner();
        if (planner != null) {
            planner.openEndSessionModal(() -> {
                refreshActiveSessionPill();
                if (onEnded != null) {
                    onEnded.run();
                }
            }, () -> {
                refreshActiveSessionPill();
                if (onCancelled != null) {
                    onCancelled.run();
                }
            });
        } else if (onCancelled != null) {
            onCancelled.run();
        }
    }

    private StudyPlannerPanel selectAndGetPlanner() {
        Tab plannerTab = tabsById.get(UiPreferences.TAB_PLANNER);
        if (plannerTab == null) {
            return null;
        }
        tabPane.getSelectionModel().select(plannerTab);
        if (tabPane.getSelectionModel().getSelectedItem() != plannerTab) {
            return null;
        }
        return panelMap.get(plannerTab) instanceof StudyPlannerPanel planner ? planner : null;
    }

    /** Returns {@code true} when a study session is currently active. */
    public boolean hasActiveSession() {
        Tab plannerTab = tabsById.get(UiPreferences.TAB_PLANNER);
        RefreshablePanel initialized = plannerTab != null ? panelMap.get(plannerTab) : null;
        if (initialized instanceof StudyPlannerPanel planner) {
            return planner.hasActiveSession();
        }
        return studyService.getActiveSession().filter(StudySession::isActive).isPresent();
    }

    /**
     * Handles the 3-way active-session check before delegating to the normal close/Drive exit flow.
     *
     * @param continueExit   normal exit continuation (flush + Drive/local save + {@code Platform.exit()})
     * @param promptSupplier supplies the user's choice when an active session is running
     */
    public void handleWindowClose(Runnable continueExit, Supplier<ActiveSessionCloseChoice> promptSupplier) {
        handleWindowClose(continueExit, promptSupplier, null);
    }

    /**
     * Handles the 3-way active-session check before delegating to the normal close/Drive exit flow,
     * notifying {@code onFlushFailed} if flushing live session notes fails on {@code KEEP_RUNNING}.
     */
    public void handleWindowClose(Runnable continueExit,
                                  Supplier<ActiveSessionCloseChoice> promptSupplier,
                                  Runnable onFlushFailed) {
        if (endSessionCloseInProgress) {
            return;
        }
        if (!hasActiveSession()) {
            continueExit.run();
            return;
        }
        ActiveSessionCloseChoice choice = promptSupplier != null
                ? promptSupplier.get() : ActiveSessionCloseChoice.CANCEL;
        if (choice == null || choice == ActiveSessionCloseChoice.CANCEL) {
            return;
        }
        if (choice == ActiveSessionCloseChoice.STOP_AND_FINISH) {
            endSessionCloseInProgress = true;
            stopActiveSessionFromHeader(
                    () -> {
                        endSessionCloseInProgress = false;
                        continueExit.run();
                    },
                    () -> endSessionCloseInProgress = false);
        } else if (choice == ActiveSessionCloseChoice.KEEP_RUNNING) {
            if (flushLiveSessionNotesOnly()) {
                continueExit.run();
            } else if (onFlushFailed != null) {
                onFlushFailed.run();
            }
        }
    }

    private boolean flushLiveSessionNotesOnly() {
        Tab plannerTab = tabsById.get(UiPreferences.TAB_PLANNER);
        RefreshablePanel initialized = plannerTab != null ? panelMap.get(plannerTab) : null;
        if (initialized instanceof StudyPlannerPanel planner) {
            return planner.flushLiveSessionNotes();
        }
        return true;
    }

    /** Stops background FX timelines and disposes detached listeners cleanly before shutdown. */
    public void stopBackgroundTimers() {
        stopHeaderSessionTimer();
        Tab plannerTab = tabsById.get(UiPreferences.TAB_PLANNER);
        RefreshablePanel initialized = plannerTab != null ? panelMap.get(plannerTab) : null;
        if (initialized instanceof StudyPlannerPanel planner) {
            planner.stopBackgroundTimers();
        }
        if (profilePanel != null) {
            profilePanel.dispose();
        }
    }

    /** Re-checks Drive sync state and resumes maintenance after a startup conflict is resolved. */
    private void refreshSyncStatusBadge() {
        // Stale-result fence: only the newest in-flight check may update the
        // badge, so a check started before sign-out can't resurface it.
        int generation = ++syncBadgeGeneration;
        syncStatusBadge.setText("Checking sync…");
        syncStatusBadge.setGraphic(null);
        syncStatusBadge.getStyleClass().removeAll("header-pill-success", "header-pill-warning");
        setSyncBadgeVisible(true);
        CompletableFuture.supplyAsync(googleDriveService::checkSyncStatus)
                .whenComplete((status, error) -> Platform.runLater(() -> {
                    if (generation != syncBadgeGeneration) {
                        return;
                    }
                    GoogleDriveService.SyncStatus resolvedStatus = (error != null || status == null)
                            ? GoogleDriveService.SyncStatus.UNKNOWN : status;
                    applySyncStatusBadge(resolvedStatus);
                    switch (resolvedStatus) {
                        case UP_TO_DATE, LOCAL_NEWER, DISABLED -> runStartupMaintenance();
                        // An unknown result cannot establish that an earlier conflict was resolved.
                        default -> { }
                    }
                }));
    }

    private void applySyncStatusBadge(GoogleDriveService.SyncStatus status) {
        // Direct applies are authoritative: invalidate any in-flight check.
        syncBadgeGeneration++;
        if (status == GoogleDriveService.SyncStatus.DISABLED
                || !googleDriveService.isIntegrationEnabled()
                || !googleDriveService.isSignedIn()) {
            setSyncBadgeVisible(false);
            return;
        }
        String icon;
        String text;
        String pillAccentClass = null;
        String iconColor = "#ffffff";
        switch (status) {
            case UP_TO_DATE -> { icon = "\u2713"; text = "In sync"; pillAccentClass = "header-pill-success"; iconColor = "#b9f6ca"; }
            case LOCAL_NEWER -> { icon = "\u2191"; text = "Local is newer"; }
            case DRIVE_NEWER -> { icon = "\u2193"; text = "Drive is newer"; }
            case CONFLICT -> { icon = "\u26A0"; text = "Sync conflict"; pillAccentClass = "header-pill-warning"; iconColor = "#ffe082"; }
            default -> { icon = "?"; text = "Sync unknown"; }
        }
        syncStatusBadge.getStyleClass().removeAll("header-pill-success", "header-pill-warning");
        if (pillAccentClass != null) {
            syncStatusBadge.getStyleClass().add(pillAccentClass);
        }
        Label iconLabel = TaskStyleUtils.iconLabel(icon, 12);
        TaskStyleUtils.textColor(iconLabel, iconColor);
        syncStatusBadge.setGraphic(iconLabel);
        syncStatusBadge.setText(text);
        setSyncBadgeVisible(true);
    }

    private void setSyncBadgeVisible(boolean visible) {
        syncStatusBadge.setVisible(visible);
        syncStatusBadge.setManaged(visible);
    }

    private void resolveDriveSyncOnStartup() {
        if (googleDriveService.hasPendingDownload() || googleDriveService.hasFailedPendingDownload()) {
            refreshSyncStatusBadge();
            showStartupAlert("Google Drive Sync",
                    "A staged Drive download could not be fully applied. "
                            + "Resolve it from the Profile window before StudySync mutates delayed tasks or goals.");
            return;
        }

        if (!googleDriveService.isIntegrationEnabled() || !googleDriveService.isSignedIn()) {
            applySyncStatusBadge(GoogleDriveService.SyncStatus.DISABLED);
            runStartupMaintenance();
            return;
        }

        int generation = ++syncBadgeGeneration;
        CompletableFuture.supplyAsync(googleDriveService::checkSyncStatus)
                .whenComplete((status, error) -> Platform.runLater(() -> {
                    if (generation != syncBadgeGeneration) {
                        return;
                    }
                    if (error != null) {
                        logger.warn("Failed to resolve startup Drive sync state", error);
                        handleStartupSyncStatus(GoogleDriveService.SyncStatus.UNKNOWN);
                        return;
                    }
                    handleStartupSyncStatus(status);
                }));
    }

    private void handleStartupSyncStatus(GoogleDriveService.SyncStatus status) {
        applySyncStatusBadge(status);
        switch (status) {
            case DRIVE_NEWER -> showStartupAlert("Google Drive Sync",
                    "A newer database is available on Google Drive. Download it from the Profile window before "
                            + "StudySync updates delayed tasks or goals.");
            case CONFLICT -> showStartupAlert("Google Drive Sync Conflict",
                    "Google Drive has newer data while this device also has unsaved local changes. Resolve the "
                            + "conflict from the Profile window before StudySync updates delayed tasks or goals.");
            case UP_TO_DATE, LOCAL_NEWER, UNKNOWN, DISABLED -> runStartupMaintenance();
        }
    }

    private void runStartupMaintenance() {
        // Check at the point of mutation: a download may have been staged while a check was in flight.
        if (startupMaintenanceComplete || googleDriveService.hasPendingDownload()
                || googleDriveService.hasFailedPendingDownload()) {
            return;
        }
        googleDriveService.runStartupMaintenanceWithoutDirtyTracking(() -> {
            studyService.releaseOverdueSweep();
            markDelayedTasksOnStartup();
            processDelayedGoalsOnStartup();
            startupMaintenanceComplete = true;
            refreshAllPanels();
        });
    }

    private void markDelayedTasksOnStartup() {
        try {
            int count = taskService.markDelayedTasks();
            if (count > 0) {
                logger.info("Marked {} overdue task(s) as DELAYED on startup", count);
            }
        } catch (Exception e) {
            logger.error("Failed to mark delayed tasks on startup", e);
        }
    }

    private void processDelayedGoalsOnStartup() {
        // Separate from the sweep: maintenance runs once, so a failed repair must not skip it.
        try {
            studyService.normalizeAchievedGoalChecklists();
        } catch (Exception e) {
            logger.error("Failed to normalize achieved goal checklists on startup", e);
        }
        try {
            StudyService.GoalDelayProcessingResult result = studyService.processAllDelayedGoals();
            if (result.missedAttempts() > 0) {
                logger.info("Marked {} overdue study goal attempt(s) as missed", result.missedAttempts());
            }
        } catch (Exception e) {
            logger.error("Failed to process delayed goals on startup", e);
        }
    }

    private void showStartupAlert(String title, String message) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.initOwner(tabPane.getScene() != null ? tabPane.getScene().getWindow() : null);
        alert.setTitle(title);
        alert.setHeaderText(title);
        alert.setContentText(message);
        styleDialogPane(alert.getDialogPane());
        alert.show();
    }

    private void refreshAllPanels() {
        for (RefreshablePanel panel : panelMap.values()) {
            try {
                panel.updateDisplay();
            } catch (Exception e) {
                logger.warn("Failed to refresh panel {}", panel.getClass().getSimpleName(), e);
            }
        }
    }

    /** Flushes unsaved editor state before a local checkpoint or Drive upload. */
    public boolean flushPendingChanges() {
        for (RefreshablePanel panel : panelMap.values()) {
            if (!flushPanel(panel)) {
                return false;
            }
        }
        return true;
    }

    private boolean flushPanel(RefreshablePanel panel) {
        try {
            return panel.flushPendingChanges();
        } catch (RuntimeException e) {
            logger.warn("Failed to flush pending changes from {}", panel.getClass().getSimpleName(), e);
            return false;
        }
    }

    AppNavigator getAppNavigator() {
        return appNavigator;
    }

    private void openTaskInTasksTab(String taskId) {
        if (selectTabForNavigation(UiPreferences.TAB_TASKS) instanceof TaskManagementPanel taskPanel) {
            taskPanel.refreshData();
            taskPanel.selectTaskById(taskId);
        }
    }

    private void openDateInPlannerTab(java.time.LocalDate date) {
        if (selectTabForNavigation(UiPreferences.TAB_PLANNER) instanceof StudyPlannerPanel plannerPanel) {
            plannerPanel.openDate(date);
        }
    }

    private void openDateInDiaryTab(java.time.LocalDate date) {
        if (selectTabForNavigation(UiPreferences.TAB_DIARY) instanceof ReflectionDiaryPanel diaryPanel) {
            diaryPanel.openDate(date);
        }
    }

    private void bringMainWindowToFront() {
        if (primaryStage != null) {
            if (primaryStage.isIconified()) {
                primaryStage.setIconified(false);
            }
            primaryStage.toFront();
            primaryStage.requestFocus();
        }
    }

    private RefreshablePanel selectTabForNavigation(String tabId) {
        Tab targetTab = tabsById.get(tabId);
        if (targetTab == null || tabPane == null) {
            return null;
        }
        suppressNextTabRefresh = true;
        try {
            tabPane.getSelectionModel().select(targetTab);
        } finally {
            suppressNextTabRefresh = false;
        }
        bringMainWindowToFront();
        return tabPane.getSelectionModel().getSelectedItem() == targetTab ? panelMap.get(targetTab) : null;
    }

    private void handleDataChanged() {
        Runnable refresh = () -> {
            if (headerActiveSession != null && headerActiveSession.isActive()) {
                cachedHeaderSessionId = headerActiveSession.getId();
                cachedHeaderLinkSummary = resolveSessionLinkSummary(headerActiveSession);
                updateHeaderSessionText();
            } else {
                cachedHeaderSessionId = null;
                cachedHeaderLinkSummary = null;
            }
            if (profileStage != null && profileStage.isShowing() && profilePanel != null) {
                profilePanel.refreshAnalyticsOnly();
            }
        };
        if (Platform.isFxApplicationThread()) {
            refresh.run();
        } else {
            Platform.runLater(refresh);
        }
    }

    private void handleExternalSessionDeleted(String sessionId) {
        Runnable handle = () -> {
            Tab plannerTab = tabsById.get(UiPreferences.TAB_PLANNER);
            RefreshablePanel initialized = plannerTab != null ? panelMap.get(plannerTab) : null;
            if (initialized instanceof StudyPlannerPanel planner) {
                planner.onExternalSessionDeleted(sessionId);
            }
            refreshActiveSessionPill();
        };
        if (Platform.isFxApplicationThread()) {
            handle.run();
        } else {
            Platform.runLater(handle);
        }
    }

    private void showProfileWindow() {
        if (profileStage != null && profileStage.isShowing()) {
            profileStage.toFront();
            profileStage.requestFocus();
            if (profilePanel != null) {
                profilePanel.refreshAnalyticsOnly();
            }
            return;
        }
        profileStage = new Stage();
        profileStage.setTitle("Study Profile & Analytics");
        if (tabPane.getScene() != null && tabPane.getScene().getWindow() != null) {
            profileStage.initOwner(tabPane.getScene().getWindow());
        }

        profilePanel = new ProfileViewPanel(
                studyService, dateTimeService, scoringService, googleDriveService,
                uiExecutor, themeManager, toastHost, appNavigator, onStagedDownloadRestart);

        Scene profileScene = new Scene(profilePanel, 1000, 700);
        themeManager.registerScene(profileScene);

        profileStage.setScene(profileScene);
        // Drive actions (upload/download/sign-in) happen in the Profile window,
        // so dispose listeners/OAuth and re-check once it closes.
        profileStage.setOnHidden(e -> {
            ProfileViewPanel closing = profilePanel;
            profileStage = null;
            profilePanel = null;
            if (closing != null) {
                closing.dispose();
            }
            refreshSyncStatusBadge();
        });
        profileStage.setMinWidth(900);
        profileStage.setMinHeight(600);
        profileStage.setWidth(1000);
        profileStage.setHeight(700);
        profileStage.show();

        profilePanel.updateDisplay();
    }

    private void showModal(Node content) {
        if (modalManager != null) {
            modalManager.show(content);
        }
    }

    private void closeModal() {
        if (modalManager != null) {
            modalManager.closeTop();
        }
    }
}
