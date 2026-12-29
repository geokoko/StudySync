package com.studysync.presentation.ui;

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
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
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

    private final TaskService taskService;
    private final CategoryService categoryService;
    private final StudyService studyService;
    private final DateTimeService dateTimeService;
    private final ScoringService scoringService;
    private final GoogleDriveService googleDriveService;
    private final Executor uiExecutor;
    /** Holds only initialized tabs so hidden tabs never query H2 until first selected. */
    private Map<Tab, RefreshablePanel> panelMap = new LinkedHashMap<>();
    private Map<Tab, Supplier<RefreshablePanel>> panelFactories = Map.of();
    private TabPane tabPane;
    private StackPane overlayLayer;
    private Button syncStatusBadge;
    private Stage profileStage;
    private ProfileViewPanel profilePanel;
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
                googleDriveService, UiExecutor.shared());
    }

    @Autowired
    public StudySyncUI(TaskService taskService,
                       CategoryService categoryService,
                       StudyService studyService,
                       DateTimeService dateTimeService,
                       ScoringService scoringService,
                       GoogleDriveService googleDriveService,
                       UiExecutor uiExecutor) {
        this(taskService, categoryService, studyService, dateTimeService, scoringService,
                googleDriveService, (Executor) Objects.requireNonNull(uiExecutor, "uiExecutor"));
    }

    StudySyncUI(TaskService taskService,
                CategoryService categoryService,
                StudyService studyService,
                DateTimeService dateTimeService,
                ScoringService scoringService,
                GoogleDriveService googleDriveService,
                Executor uiExecutor) {
        this.taskService = Objects.requireNonNull(taskService, "taskService");
        this.categoryService = Objects.requireNonNull(categoryService, "categoryService");
        this.studyService = Objects.requireNonNull(studyService, "studyService");
        this.dateTimeService = Objects.requireNonNull(dateTimeService, "dateTimeService");
        this.scoringService = Objects.requireNonNull(scoringService, "scoringService");
        this.googleDriveService = Objects.requireNonNull(googleDriveService, "googleDriveService");
        this.uiExecutor = Objects.requireNonNull(uiExecutor, "uiExecutor");
    }

    public void start(Stage primaryStage, javafx.application.HostServices hostServices) {
        Application.setUserAgentStylesheet(Application.STYLESHEET_MODENA);
        // Building the initial panel reads goals; runStartupMaintenance releases the sweep.
        studyService.holdOverdueSweep();
        panelMap = new LinkedHashMap<>();
        Map<Tab, Supplier<RefreshablePanel>> factories = new LinkedHashMap<>();

        Tab calendarTab = new Tab("Calendar View");
        calendarTab.setGraphic(TaskStyleUtils.iconLabel("\u25A6", 14));
        factories.put(calendarTab, () -> new CalendarViewPanel(this.studyService, this.taskService,
                this.scoringService, this.dateTimeService, this.uiExecutor, false));

        Tab plannerTab = new Tab("Study Planner");
        plannerTab.setGraphic(TaskStyleUtils.iconLabel("\u270E", 14));
        factories.put(plannerTab, () -> new StudyPlannerPanel(this.studyService, this.dateTimeService,
                this.taskService, this::showModal, this::closeModal, false));

        Tab reflectionTab = new Tab("Reflection Diary");
        reflectionTab.setGraphic(TaskStyleUtils.iconLabel("\u2605", 14));
        factories.put(reflectionTab, () -> new ReflectionDiaryPanel(this.studyService, this.dateTimeService,
                url -> {
                    if (hostServices != null) {
                        hostServices.showDocument(url);
                    }
                }, this.uiExecutor));

        Tab tasksTab = new Tab("Tasks");
        tasksTab.setGraphic(TaskStyleUtils.iconLabel("\u2611", 14));
        factories.put(tasksTab, () -> new TaskManagementPanel(this.taskService, this.categoryService,
                this.studyService, this.dateTimeService, hostServices, this::showModal, this::closeModal, false));

        panelFactories = factories;

        this.tabPane = new TabPane();
        tabPane.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        restoreTabOrder();
        // Eagerly attach only the initially visible tab; hidden tabs initialize on first selection.
        ensureTabInitialized(tabPane.getSelectionModel().getSelectedItem());
        Platform.runLater(this::setupTabDragAndDrop);

        tabPane.getSelectionModel().selectedItemProperty().addListener((obs, oldTab, newTab) -> {
            if (newTab != null) {
                RefreshablePanel panel = ensureTabInitialized(newTab);
                if (panel != null) {
                    panel.updateDisplay();
                }
            }
        });
        // Panels date what they show (today, overdue); redraw the open one when the day changes.
        dateTimeService.addDateChangeListener(date -> refreshSelectedPanel());

        BorderPane mainLayout = new BorderPane();
        HBox header = createHeader();
        mainLayout.setTop(header);
        mainLayout.setCenter(tabPane);

        StackPane rootDataPane = new StackPane();
        rootDataPane.getChildren().add(mainLayout);

        overlayLayer = new StackPane();
        overlayLayer.setStyle("-fx-background-color: rgba(0, 0, 0, 0.4);");
        overlayLayer.setVisible(false);
        overlayLayer.setAlignment(Pos.CENTER);
        overlayLayer.setOnMouseClicked(event -> event.consume());
        rootDataPane.getChildren().add(overlayLayer);

        Scene scene = new Scene(rootDataPane, DEFAULT_WINDOW_WIDTH, DEFAULT_WINDOW_HEIGHT);
        scene.getStylesheets().add(getClass().getResource("/styles.css").toExternalForm());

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
        primaryStage.setWidth(DEFAULT_WINDOW_WIDTH);
        primaryStage.setHeight(DEFAULT_WINDOW_HEIGHT);
        primaryStage.setMinWidth(900);
        primaryStage.setMinHeight(600);
        primaryStage.centerOnScreen();
        primaryStage.show();

        resolveDriveSyncOnStartup();
        // When Drive is disabled/signed out, resolveDriveSyncOnStartup() already ran maintenance
        // and refreshed the active tab once; only kick off an initial refresh if maintenance is async/deferred.
        if (!startupMaintenanceComplete) {
            refreshSelectedPanel();
        }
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
        tabPane.getTabs().addAll(panelFactories.keySet());
    }

    private void setupTabDragAndDrop() {
        tabPane.setOnKeyPressed((KeyEvent event) -> {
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
                tabPane.getTabs().remove(currentIndex);
                tabPane.getTabs().add(newIndex, selectedTab);
                tabPane.getSelectionModel().select(selectedTab);
                event.consume();
            }
        });
    }

    private HBox createHeader() {
        HBox header = new HBox();
        header.setPadding(new Insets(10, 15, 10, 15));
        header.setAlignment(Pos.CENTER_LEFT);
        header.setStyle("-fx-background-color: linear-gradient(to right, #3498db, #2980b9); "
                + "-fx-border-color: #2980b9; -fx-border-width: 0 0 2 0;");

        Label appTitle = new Label("StudySync");
        TaskStyleUtils.textColor(appTitle, "#ffffff");
        TaskStyleUtils.fontBold(appTitle, 20);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button profileButton = new Button("Profile");
        profileButton.setGraphic(TaskStyleUtils.iconLabel("\u263B", 14));
        profileButton.setStyle("-fx-background-color: rgba(255,255,255,0.2); -fx-text-fill: white; "
                + "-fx-border-color: rgba(255,255,255,0.5); -fx-border-radius: 5; -fx-background-radius: 5; "
                + "-fx-font-weight: bold;");
        profileButton.setOnMouseEntered(e -> profileButton.setStyle("-fx-background-color: rgba(255,255,255,0.3); "
                + "-fx-text-fill: white; -fx-border-color: rgba(255,255,255,0.7); -fx-border-radius: 5; "
                + "-fx-background-radius: 5; -fx-font-weight: bold;"));
        profileButton.setOnMouseExited(e -> profileButton.setStyle("-fx-background-color: rgba(255,255,255,0.2); "
                + "-fx-text-fill: white; -fx-border-color: rgba(255,255,255,0.5); -fx-border-radius: 5; "
                + "-fx-background-radius: 5; -fx-font-weight: bold;"));
        profileButton.setOnAction(e -> showProfileWindow());

        syncStatusBadge = new Button();
        syncStatusBadge.setStyle(syncBadgeStyle("white"));
        syncStatusBadge.setTooltip(new Tooltip(
                "Shows whether this device or Google Drive holds the most up-to-date database. Click to re-check."));
        syncStatusBadge.setOnAction(e -> refreshSyncStatusBadge());
        setSyncBadgeVisible(false);

        header.setSpacing(12);
        header.getChildren().addAll(appTitle, spacer, syncStatusBadge, profileButton);
        return header;
    }

    private static String syncBadgeStyle(String textColor) {
        return "-fx-background-color: rgba(255,255,255,0.15); -fx-background-radius: 12; "
                + "-fx-padding: 4 10 4 10; -fx-font-weight: bold; -fx-font-size: 12px; "
                + "-fx-text-fill: " + textColor + ";";
    }

    /** Re-checks Drive sync state and resumes maintenance after a startup conflict is resolved. */
    private void refreshSyncStatusBadge() {
        // Stale-result fence: only the newest in-flight check may update the
        // badge, so a check started before sign-out can't resurface it.
        int generation = ++syncBadgeGeneration;
        syncStatusBadge.setText("Checking sync…");
        syncStatusBadge.setGraphic(null);
        setSyncBadgeVisible(true);
        CompletableFuture.supplyAsync(googleDriveService::checkSyncStatus)
                .whenComplete((status, error) -> Platform.runLater(() -> {
                    if (generation != syncBadgeGeneration) {
                        return;
                    }
                    GoogleDriveService.SyncStatus resolvedStatus = error != null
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
        String color;
        switch (status) {
            case UP_TO_DATE -> { icon = "\u2713"; text = "In sync"; color = "#b9f6ca"; }
            case LOCAL_NEWER -> { icon = "\u2191"; text = "Local is newer"; color = "white"; }
            case DRIVE_NEWER -> { icon = "\u2193"; text = "Drive is newer"; color = "white"; }
            case CONFLICT -> { icon = "\u26A0"; text = "Sync conflict"; color = "#ffe082"; }
            default -> { icon = "?"; text = "Sync unknown"; color = "white"; }
        }
        Label iconLabel = TaskStyleUtils.iconLabel(icon, 12);
        TaskStyleUtils.textColor(iconLabel, color.equals("white") ? "#ffffff" : color);
        syncStatusBadge.setGraphic(iconLabel);
        syncStatusBadge.setText(text);
        syncStatusBadge.setStyle(syncBadgeStyle(color));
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
            try {
                if (!panel.flushPendingChanges()) {
                    return false;
                }
            } catch (RuntimeException e) {
                logger.warn("Failed to flush pending changes from {}", panel.getClass().getSimpleName(), e);
                return false;
            }
        }
        return true;
    }

    private void showProfileWindow() {
        if (profileStage != null && profileStage.isShowing()) {
            profileStage.toFront();
            profileStage.requestFocus();
            if (profilePanel != null) {
                profilePanel.updateDisplay();
            }
            return;
        }
        profileStage = new Stage();
        profileStage.setTitle("Study Profile & Analytics");
        if (tabPane.getScene() != null && tabPane.getScene().getWindow() != null) {
            profileStage.initOwner(tabPane.getScene().getWindow());
        }

        profilePanel = new ProfileViewPanel(
                studyService, dateTimeService, scoringService, googleDriveService, uiExecutor);

        Scene profileScene = new Scene(profilePanel, 1000, 700);
        profileScene.getStylesheets().add(getClass().getResource("/styles.css").toExternalForm());

        profileStage.setScene(profileScene);
        // Drive actions (upload/download/sign-in) happen in the Profile window,
        // so re-check once it closes and resume any deferred maintenance when safe.
        profileStage.setOnHidden(e -> {
            profileStage = null;
            profilePanel = null;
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
        if (overlayLayer != null) {
            overlayLayer.getChildren().clear();
            overlayLayer.getChildren().add(content);
            overlayLayer.setVisible(true);
        }
    }

    private void closeModal() {
        if (overlayLayer != null) {
            overlayLayer.setVisible(false);
            overlayLayer.getChildren().clear();
        }
    }
}
