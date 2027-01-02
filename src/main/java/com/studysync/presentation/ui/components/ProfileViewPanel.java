package com.studysync.presentation.ui.components;

import com.studysync.StudySyncApplication;
import com.studysync.domain.service.StudyService;
import com.studysync.domain.service.DateTimeService;
import com.studysync.domain.service.ScoreBreakdown;
import com.studysync.domain.service.ScoringService;
import com.studysync.domain.entity.StudySession;
import com.studysync.domain.entity.StudyGoal;
import com.studysync.integration.drive.GoogleDriveService;
import com.studysync.presentation.ui.AppNavigator;
import com.studysync.presentation.ui.ThemeManager;
import com.studysync.presentation.ui.ToastHost;
import com.studysync.presentation.ui.UiExecutor;
import com.studysync.presentation.ui.UiPreferences;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.Node;
import javafx.scene.chart.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * Profile view panel showing comprehensive user analytics including focus data,
 * productivity metrics, and visual graphs for self-assessment and improvement.
 */
public class ProfileViewPanel extends ScrollPane implements RefreshablePanel {
    private static final Logger logger = LoggerFactory.getLogger(ProfileViewPanel.class);
    private final StudyService studyService;
    private final DateTimeService dateTimeService;
    private final ScoringService scoringService;
    private final GoogleDriveService googleDriveService;
    private final Executor backgroundExecutor;
    private final ThemeManager themeManager;
    private final ToastHost toastHost;
    private final AppNavigator appNavigator;
    private final Runnable onStagedDownloadRestart;
    private volatile GoogleDriveService.SyncStatus lastKnownSyncStatus = GoogleDriveService.SyncStatus.UNKNOWN;
    private int analyticsLoadGeneration;
    private int driveCheckGeneration;
    private int signInGeneration;
    private boolean driveActionInFlight;
    private boolean signInInFlight;
    private boolean syncCheckInFlight;
    private AtomicBoolean activeSignInCancelToken;
    private ChangeListener<UiPreferences.ThemeMode> themeModeListener;
    private List<StudyGoal> cachedGoalHistory = List.of();
    
    // UI Components for dynamic updates
    /** Size of the analytics window, in days. Used for both the score and the off-day count. */
    private static final int SCORE_WINDOW_DAYS = 30;

    private VBox statsContainer;
    private VBox chartsContainer;
    private Label goalHistoryCountLabel;
    private VBox recentGoalsContainer;
    private Label profileSummaryLabel;
    private ProgressBar productivityRating;
    private Label productivityLabel;
    private Label analyticsLoadingLabel;
    private Label driveStatusLabel;
    private Label driveHintLabel;
    private Label driveActionStatusLabel;
    private Button driveSignInButton;
    private Button driveCancelSignInButton;
    private Button driveSignOutButton;
    private Button driveSyncButton;
    private Button driveDownloadButton;
    private Button saveLocallyButton;
    
    public ProfileViewPanel(StudyService studyService, DateTimeService dateTimeService,
                           ScoringService scoringService, GoogleDriveService googleDriveService) {
        this(studyService, dateTimeService, scoringService, googleDriveService, UiExecutor.shared());
    }

    public ProfileViewPanel(StudyService studyService, DateTimeService dateTimeService,
                           ScoringService scoringService, GoogleDriveService googleDriveService,
                           Executor backgroundExecutor) {
        this(studyService, dateTimeService, scoringService, googleDriveService, backgroundExecutor, null, null);
    }

    public ProfileViewPanel(StudyService studyService, DateTimeService dateTimeService,
                           ScoringService scoringService, GoogleDriveService googleDriveService,
                           Executor backgroundExecutor, ThemeManager themeManager, ToastHost toastHost) {
        this(studyService, dateTimeService, scoringService, googleDriveService,
                backgroundExecutor, themeManager, toastHost, AppNavigator.noOp());
    }

    public ProfileViewPanel(StudyService studyService, DateTimeService dateTimeService,
                           ScoringService scoringService, GoogleDriveService googleDriveService,
                           Executor backgroundExecutor, ThemeManager themeManager, ToastHost toastHost,
                           AppNavigator appNavigator) {
        this(studyService, dateTimeService, scoringService, googleDriveService,
                backgroundExecutor, themeManager, toastHost, appNavigator, null);
    }

    public ProfileViewPanel(StudyService studyService, DateTimeService dateTimeService,
                           ScoringService scoringService, GoogleDriveService googleDriveService,
                           Executor backgroundExecutor, ThemeManager themeManager, ToastHost toastHost,
                           AppNavigator appNavigator, Runnable onStagedDownloadRestart) {
        this.studyService = studyService;
        this.dateTimeService = dateTimeService;
        this.scoringService = scoringService;
        this.googleDriveService = googleDriveService;
        this.backgroundExecutor = backgroundExecutor != null ? backgroundExecutor : UiExecutor.shared();
        this.themeManager = themeManager;
        this.toastHost = toastHost;
        this.appNavigator = appNavigator != null ? appNavigator : AppNavigator.noOp();
        this.onStagedDownloadRestart = onStagedDownloadRestart;
        
        // Create main content container
        VBox mainContent = new VBox(20);
        mainContent.setPadding(new Insets(20));
        mainContent.getStyleClass().add("panel-bg");
        
        // Set up ScrollPane properties
        this.setContent(mainContent);
        this.setFitToWidth(true);
        this.setFitToHeight(false);
        this.setHbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        this.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        this.getStyleClass().add("tab-content-area");
        
        initializeComponents(mainContent);
    }

    private void initializeComponents(VBox mainContent) {
        // Header
        Label headerLabel = new Label("Study Profile & Analytics");
        headerLabel.setGraphic(TaskStyleUtils.iconLabel("\u2606", 24));
        TaskStyleUtils.fontBold(headerLabel, 24);
        analyticsLoadingLabel = new Label("Loading analytics…");
        TaskStyleUtils.fontItalic(analyticsLoadingLabel, 12);
        TaskStyleUtils.textColor(analyticsLoadingLabel, TaskStyleUtils.COLOR_MUTED);
        analyticsLoadingLabel.setVisible(false);
        analyticsLoadingLabel.setManaged(false);
        Region headerSpacer = new Region();
        HBox.setHgrow(headerSpacer, Priority.ALWAYS);
        HBox headerRow = new HBox(12, headerLabel, headerSpacer, analyticsLoadingLabel);
        headerRow.setAlignment(Pos.CENTER_LEFT);
        
        VBox driveSyncSection = createDriveSyncSection();
        
        // Profile summary
        VBox profileSection = createProfileSummarySection();
        
        // Statistics cards
        HBox statsSection = createStatsSection();
        
        // Goal history section
        VBox goalHistorySection = createGoalHistorySection();
        
        // Charts section
        VBox chartsSection = createChartsSection();
        
        mainContent.getChildren().add(headerRow);
        if (themeManager != null) {
            mainContent.getChildren().add(createAppearanceSection());
        }
        mainContent.getChildren().addAll(driveSyncSection, profileSection, statsSection,
                goalHistorySection, chartsSection);
    }

    private VBox createAppearanceSection() {
        VBox section = new VBox(10);
        section.getStyleClass().add("section-card-light");

        Label title = new Label("Appearance");
        title.setGraphic(TaskStyleUtils.iconLabel("\u25D0", 18));
        TaskStyleUtils.fontBold(title, 18);

        Label hint = new Label("Theme preference is saved locally for this machine and never affects Google Drive sync.");
        hint.setWrapText(true);
        TaskStyleUtils.fontNormal(hint, 12);
        TaskStyleUtils.textColor(hint, TaskStyleUtils.COLOR_MUTED);

        Label themeLabel = new Label("Theme:");
        TaskStyleUtils.fontSemiBold(themeLabel, 13);

        ComboBox<UiPreferences.ThemeMode> themeSelector = new ComboBox<>();
        themeSelector.getItems().addAll(UiPreferences.ThemeMode.values());
        themeSelector.setValue(themeManager.getThemeMode());
        themeSelector.setAccessibleText("Application theme");
        themeSelector.setPrefWidth(160);
        themeSelector.valueProperty().addListener((obs, oldMode, newMode) -> {
            if (newMode != null && newMode != themeManager.getThemeMode()) {
                themeManager.setThemeMode(newMode);
            }
        });
        themeModeListener = (obs, oldMode, newMode) -> {
            if (newMode != null && themeSelector.getValue() != newMode) {
                themeSelector.setValue(newMode);
            }
        };
        themeManager.themeModeProperty().addListener(themeModeListener);

        HBox row = new HBox(12, themeLabel, themeSelector);
        row.setAlignment(Pos.CENTER_LEFT);
        section.getChildren().addAll(title, row, hint);
        return section;
    }
    
    private VBox createDriveSyncSection() {
        VBox section = new VBox(12);
        section.getStyleClass().add("section-card-light");
        
        Label title = new Label("Google Drive Sync");
        title.setGraphic(TaskStyleUtils.iconLabel("\u2601", 18));
        TaskStyleUtils.fontBold(title, 18);
        
        driveStatusLabel = new Label();
        driveStatusLabel.setWrapText(true);
        TaskStyleUtils.fontNormal(driveStatusLabel, 13);
        
        driveHintLabel = new Label();
        driveHintLabel.setWrapText(true);
        TaskStyleUtils.fontItalic(driveHintLabel, 12);
        TaskStyleUtils.textColor(driveHintLabel, TaskStyleUtils.COLOR_MUTED);
        
        driveActionStatusLabel = new Label();
        driveActionStatusLabel.setWrapText(true);
        TaskStyleUtils.fontNormal(driveActionStatusLabel, 12);
        TaskStyleUtils.textColor(driveActionStatusLabel, TaskStyleUtils.COLOR_SUCCESS);
        
        driveSignInButton = new Button("Sign in with Google");
        driveSignInButton.setGraphic(TaskStyleUtils.iconLabel("\u2192", 14));
        driveSignInButton.getStyleClass().add("btn-google");
        driveSignInButton.setOnAction(e -> beginGoogleSignIn());

        driveCancelSignInButton = new Button("Cancel sign-in");
        driveCancelSignInButton.getStyleClass().add("btn-cancel");
        driveCancelSignInButton.setVisible(false);
        driveCancelSignInButton.setManaged(false);
        driveCancelSignInButton.setOnAction(e -> cancelGoogleSignIn());
        
        driveSignOutButton = new Button("Sign out");
        driveSignOutButton.setGraphic(TaskStyleUtils.iconLabel("\u2716", 14));
        driveSignOutButton.getStyleClass().add("btn-gray");
        driveSignOutButton.setOnAction(e -> runDriveAction(
            "Signing out…",
            () -> {
                googleDriveService.signOut();
                return true;
            },
            "Disconnected from Google Drive.",
            "Failed to sign out from Google."
        ));
        
        driveSyncButton = new Button("Sync to Drive now");
        driveSyncButton.setGraphic(TaskStyleUtils.iconLabel("\u2191", 14));
        driveSyncButton.getStyleClass().add("btn-success");
        driveSyncButton.setOnAction(e -> beginDriveUpload());

        driveDownloadButton = new Button("Download from Drive");
        driveDownloadButton.setGraphic(TaskStyleUtils.iconLabel("\u2193", 14));
        driveDownloadButton.getStyleClass().add("btn-orange-download");
        driveDownloadButton.setOnAction(e -> beginStagedDownload());

        saveLocallyButton = new Button("Save Locally");
        saveLocallyButton.setGraphic(TaskStyleUtils.iconLabel("\u2611", 14));
        saveLocallyButton.getStyleClass().add("btn-primary");
        saveLocallyButton.setOnAction(e -> runDriveAction(
            "Saving database to disk…",
            () -> googleDriveService.saveLocally(),
            "Saved! Local checkpoint completed and the file looks fresh.",
            "Save failed. Check logs for details."
        ));

        FlowPane buttonRow = new FlowPane(12, 8, driveSignInButton, driveCancelSignInButton,
                driveSignOutButton, driveSyncButton, driveDownloadButton, saveLocallyButton);
        buttonRow.setAlignment(Pos.CENTER_LEFT);
        
        section.getChildren().addAll(title, driveStatusLabel, driveHintLabel, buttonRow, driveActionStatusLabel);
        return section;
    }
    
    /** Releases listeners, cancels any in-flight OAuth attempt, and ignores stale async callbacks. */
    public void dispose() {
        analyticsLoadGeneration++;
        driveCheckGeneration++;
        if (themeManager != null && themeModeListener != null) {
            themeManager.themeModeProperty().removeListener(themeModeListener);
            themeModeListener = null;
        }
        if (signInInFlight || activeSignInCancelToken != null) {
            cancelGoogleSignIn();
        }
    }

    private void refreshDriveSyncState() {
        int generation = ++driveCheckGeneration;
        if (googleDriveService == null || !googleDriveService.isIntegrationEnabled()) {
            syncCheckInFlight = false;
            lastKnownSyncStatus = GoogleDriveService.SyncStatus.DISABLED;
            driveStatusLabel.setText("Google Drive sync is currently disabled. Configure config/google/drive.properties to enable it.");
            driveHintLabel.setText("Once enabled, StudySync will store the H2 database inside a private folder in your Google Drive account.");
            driveActionStatusLabel.setText("");
            updateDriveButtons();
            return;
        }
        if (googleDriveService.isSignedIn()) {
            driveDownloadButton.setText(googleDriveService.isRestartSupported()
                    ? "Download from Drive & Restart"
                    : "Download from Drive & Apply on Next Launch");
            syncCheckInFlight = true;
            updateDriveButtons();
            driveStatusLabel.setText("Connected as " + googleDriveService.getSignedInAccountEmail().orElse("Google Account") + ".");
            driveStatusLabel.setGraphic(null);
            driveHintLabel.setText("Checking Google Drive sync status…");
            CompletableFuture.supplyAsync(googleDriveService::checkSyncStatus, backgroundExecutor)
                    .whenComplete((status, error) -> Platform.runLater(() -> {
                        if (generation != driveCheckGeneration) {
                            return;
                        }
                        syncCheckInFlight = false;
                        if (error != null || status == null) {
                            lastKnownSyncStatus = GoogleDriveService.SyncStatus.UNKNOWN;
                            driveHintLabel.setText("Unable to determine sync status right now.");
                            updateDriveButtons();
                            return;
                        }
                        applySyncStatus(status);
                    }));
        } else {
            syncCheckInFlight = false;
            lastKnownSyncStatus = GoogleDriveService.SyncStatus.UNKNOWN;
            driveStatusLabel.setText("Not signed in with Google yet.");
            driveHintLabel.setText("Sign in to store your StudySync H2 database in your private Google Drive for safe multi-device access.");
            updateDriveButtons();
        }
    }

    private void applySyncStatus(GoogleDriveService.SyncStatus status) {
        lastKnownSyncStatus = status;
        String email = googleDriveService.getSignedInAccountEmail().orElse("Google Account");
        switch (status) {
            case CONFLICT -> {
                driveStatusLabel.setText("Connected as " + email + ". Local unsaved changes conflict with a newer Drive database.");
                driveStatusLabel.setGraphic(TaskStyleUtils.iconLabel("\u26A0", 13));
                driveHintLabel.setText("Download will stage the newer Drive database and preserve your current local DB in a backup on next launch.");
            }
            case DRIVE_NEWER -> {
                driveStatusLabel.setText("Connected as " + email + ". Google Drive has a newer database.");
                driveStatusLabel.setGraphic(TaskStyleUtils.iconLabel("\u2193", 13));
                driveHintLabel.setText("Download it to stage the newer database for next launch.");
            }
            case LOCAL_NEWER -> {
                driveStatusLabel.setText("Connected as " + email + ". This device has local changes not yet uploaded to Drive.");
                driveStatusLabel.setGraphic(TaskStyleUtils.iconLabel("\u26A0", 13));
                driveHintLabel.setText("Upload your local database, or download from Drive to stage the remote DB and keep your current local copy in a backup.");
            }
            case UP_TO_DATE -> {
                driveStatusLabel.setText("Connected as " + email + ". Local and Drive databases are in sync.");
                driveStatusLabel.setGraphic(null);
                driveHintLabel.setText("Uploads are explicit. Use Sync to Drive when you want to push this device's database.");
            }
            case UNKNOWN -> {
                driveStatusLabel.setText("Connected as " + email + ". Sync status is currently unknown.");
                driveStatusLabel.setGraphic(null);
                driveHintLabel.setText("You can still save locally or retry the Drive actions.");
            }
            case DISABLED -> {
                driveStatusLabel.setText("Google Drive sync is disabled.");
                driveStatusLabel.setGraphic(null);
                driveHintLabel.setText("Configure Google Drive settings to enable sync.");
            }
        }
        updateDriveButtons();
    }
    
    private void beginGoogleSignIn() {
        if (signInInFlight || driveActionInFlight) {
            return;
        }
        int generation = ++signInGeneration;
        AtomicBoolean cancelToken = new AtomicBoolean(false);
        activeSignInCancelToken = cancelToken;
        signInInFlight = true;
        updateDriveButtons();
        driveCancelSignInButton.setVisible(true);
        driveCancelSignInButton.setManaged(true);
        driveCancelSignInButton.setDisable(false);
        driveActionStatusLabel.setText("Opening Google sign-in in your browser…");
        Thread oauthThread = new Thread(() -> {
            Boolean result = null;
            Throwable error = null;
            try {
                result = googleDriveService.signInWithGoogle(cancelToken);
            } catch (Throwable t) {
                error = t;
            }
            Boolean finalResult = result;
            Throwable finalError = error;
            Platform.runLater(() -> {
                if (activeSignInCancelToken == cancelToken) {
                    activeSignInCancelToken = null;
                }
                signInInFlight = false;
                driveCancelSignInButton.setVisible(false);
                driveCancelSignInButton.setManaged(false);
                driveCancelSignInButton.setDisable(false);
                if (!Boolean.TRUE.equals(finalResult) && (generation != signInGeneration || cancelToken.get())) {
                    driveActionStatusLabel.setText("Google sign-in cancelled.");
                    updateDriveButtons();
                    refreshDriveSyncState();
                    return;
                }
                if (finalError != null || !Boolean.TRUE.equals(finalResult)) {
                    if (finalError != null) {
                        logger.warn("Google Drive sign-in failed", finalError);
                    }
                    String msg = "Unable to sign in with Google. Please try again.";
                    driveActionStatusLabel.setText(msg);
                    if (toastHost != null) {
                        toastHost.error(msg);
                    }
                } else {
                    String msg = "Signed in successfully. Use the Drive controls below to upload or stage a download.";
                    driveActionStatusLabel.setText(msg);
                    if (toastHost != null) {
                        toastHost.success(msg);
                    }
                }
                updateDriveButtons();
                refreshDriveSyncState();
            });
        }, "studysync-google-oauth-" + generation);
        oauthThread.setDaemon(true);
        oauthThread.start();
    }

    private void cancelGoogleSignIn() {
        signInGeneration++;
        AtomicBoolean token = activeSignInCancelToken;
        driveCancelSignInButton.setDisable(true);
        driveActionStatusLabel.setText("Cancelling Google sign-in…");
        if (googleDriveService != null) {
            if (token != null) {
                googleDriveService.cancelSignIn(token);
            } else {
                googleDriveService.cancelSignIn();
            }
        }
        updateDriveButtons();
    }

    private void beginDriveUpload() {
        if (driveActionInFlight || signInInFlight) {
            return;
        }
        driveActionInFlight = true;
        updateDriveButtons();
        driveActionStatusLabel.setText("Checking Google Drive sync status…");
        CompletableFuture.supplyAsync(googleDriveService::checkSyncStatus, backgroundExecutor)
                .whenComplete((status, error) -> Platform.runLater(() -> {
                    GoogleDriveService.SyncStatus effectiveStatus = (error != null || status == null)
                            ? GoogleDriveService.SyncStatus.UNKNOWN : status;
                    applySyncStatus(effectiveStatus);
                    if (!effectiveStatus.isVerified() || effectiveStatus == GoogleDriveService.SyncStatus.CONFLICT) {
                        driveActionInFlight = false;
                        updateDriveButtons();
                        String msg = effectiveStatus == GoogleDriveService.SyncStatus.CONFLICT
                                ? "Upload blocked: local changes conflict with a newer Drive database. Download from Drive to resolve."
                                : "Upload blocked. Could not verify the Google Drive database. Retry or save locally.";
                        driveActionStatusLabel.setText(msg);
                        if (toastHost != null) {
                            toastHost.error(msg);
                        }
                        return;
                    }
                    if (effectiveStatus == GoogleDriveService.SyncStatus.DRIVE_NEWER && !confirmOverwriteDrive()) {
                        driveActionInFlight = false;
                        updateDriveButtons();
                        driveActionStatusLabel.setText("Upload cancelled.");
                        return;
                    }
                    driveActionStatusLabel.setText("Uploading database to Google Drive…");
                    CompletableFuture.supplyAsync(googleDriveService::uploadDatabaseSnapshot)
                            .whenComplete((result, uploadError) -> Platform.runLater(() -> {
                                driveActionInFlight = false;
                                if (uploadError != null || !Boolean.TRUE.equals(result)) {
                                    if (uploadError != null) {
                                        logger.warn("Google Drive upload failed", uploadError);
                                    }
                                    String msg = "Upload failed. Check your connection and credentials.";
                                    driveActionStatusLabel.setText(msg);
                                    if (toastHost != null) {
                                        toastHost.error(msg);
                                    }
                                } else {
                                    String msg = "Upload complete!";
                                    driveActionStatusLabel.setText(msg);
                                    if (toastHost != null) {
                                        toastHost.success(msg);
                                    }
                                }
                                updateDriveButtons();
                                refreshDriveSyncState();
                            }));
                }));
    }

    private boolean confirmOverwriteDrive() {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.initOwner(getScene() != null ? getScene().getWindow() : null);
        alert.setTitle("Overwrite Newer Google Drive Database?");
        alert.setHeaderText("Google Drive has a newer database");
        alert.setContentText("Uploading now will overwrite the newer database on Google Drive with this device's copy. "
                + "Download from Drive instead if you want to keep Drive's changes.");
        if (themeManager != null) {
            themeManager.styleDialogPane(alert.getDialogPane());
        }
        ButtonType overwrite = new ButtonType("Overwrite Drive");
        ButtonType cancel = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(overwrite, cancel);
        return alert.showAndWait().filter(overwrite::equals).isPresent();
    }

    private void runDriveAction(String pendingMessage, java.util.function.Supplier<Boolean> action,
                                String successMessage, String failureMessage) {
        if (driveActionInFlight || signInInFlight) {
            return;
        }
        driveActionInFlight = true;
        updateDriveButtons();
        driveActionStatusLabel.setText(pendingMessage);
        CompletableFuture.supplyAsync(action)
            .whenComplete((result, error) -> Platform.runLater(() -> {
                driveActionInFlight = false;
                if (error != null) {
                    logger.warn("Google Drive action failed", error);
                    driveActionStatusLabel.setText(failureMessage);
                    if (toastHost != null) {
                        toastHost.error(failureMessage);
                    }
                } else if (Boolean.TRUE.equals(result)) {
                    driveActionStatusLabel.setText(successMessage);
                    if (toastHost != null) {
                        toastHost.success(successMessage);
                    }
                } else {
                    driveActionStatusLabel.setText(failureMessage);
                    if (toastHost != null) {
                        toastHost.error(failureMessage);
                    }
                }
                updateDriveButtons();
                refreshDriveSyncState();
            }));
    }

    private void beginStagedDownload() {
        if (driveActionInFlight || signInInFlight) {
            return;
        }
        driveActionInFlight = true;
        updateDriveButtons();
        driveActionStatusLabel.setText("Checking Google Drive sync status…");
        CompletableFuture.supplyAsync(googleDriveService::checkSyncStatus)
                .whenComplete((status, error) -> Platform.runLater(() -> {
                    if (error != null) {
                        driveActionInFlight = false;
                        updateDriveButtons();
                        driveActionStatusLabel.setText("Unable to check Drive status. Please try again.");
                        refreshDriveSyncState();
                        return;
                    }

                    if (!confirmDownload(status)) {
                        driveActionInFlight = false;
                        updateDriveButtons();
                        driveActionStatusLabel.setText("Drive download cancelled.");
                        refreshDriveSyncState();
                        return;
                    }

                    driveActionStatusLabel.setText("Staging database download from Google Drive…");
                    CompletableFuture.supplyAsync(googleDriveService::stageDownloadFromDrive)
                            .whenComplete((result, stageError) -> Platform.runLater(() -> {
                                driveActionInFlight = false;
                                updateDriveButtons();
                                if (stageError != null) {
                                    logger.warn("Google Drive staging failed", stageError);
                                    driveActionStatusLabel.setText("Download failed. Check your connection and credentials.");
                                    refreshDriveSyncState();
                                    return;
                                }
                                if (!Boolean.TRUE.equals(result)) {
                                    driveActionStatusLabel.setText("Download failed. Check your connection and credentials.");
                                    refreshDriveSyncState();
                                    return;
                                }

                                if (googleDriveService.isRestartSupported()) {
                                    driveActionStatusLabel.setText("Download staged. Restarting StudySync to apply it…");
                                    if (onStagedDownloadRestart != null) {
                                        onStagedDownloadRestart.run();
                                    } else {
                                        StudySyncApplication.requestRestart();
                                        Platform.exit();
                                    }
                                } else {
                                    driveActionStatusLabel.setText("Download staged. Close and reopen StudySync to apply it.");
                                    refreshDriveSyncState();
                                }
                            }));
                }));
    }

    private boolean confirmDownload(GoogleDriveService.SyncStatus status) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.initOwner(getScene() != null ? getScene().getWindow() : null);
        alert.setTitle("Stage Drive Download");
        alert.setHeaderText("Replace the local database on next launch?");
        String restartClause = googleDriveService.isRestartSupported()
                ? "StudySync will restart automatically after the download is staged."
                : "You will need to restart StudySync manually after the download is staged.";

        String body = switch (status) {
            case CONFLICT -> "Google Drive has a newer database and this device also has unsaved local changes. "
                    + "If you continue, the Drive copy will be staged now and your current local DB will be backed up on next launch. "
                    + restartClause;
            case LOCAL_NEWER -> "This device has local changes that are not on Drive. If you continue, the Drive copy will be staged "
                    + "and your current local DB will be backed up on next launch. " + restartClause;
            case DRIVE_NEWER -> "A newer database is available on Drive. Continuing will stage it for next launch. " + restartClause;
            default -> "This will stage the current Drive database for next launch. " + restartClause;
        };
        alert.setContentText(body);
        if (themeManager != null) {
            themeManager.styleDialogPane(alert.getDialogPane());
        }
        return alert.showAndWait().filter(ButtonType.OK::equals).isPresent();
    }
    
    private void updateDriveButtons() {
        boolean enabled = googleDriveService != null && googleDriveService.isIntegrationEnabled();
        boolean busy = driveActionInFlight || signInInFlight;
        boolean signedIn = enabled && googleDriveService.isSignedIn();
        boolean conflict = lastKnownSyncStatus == GoogleDriveService.SyncStatus.CONFLICT;
        driveSignInButton.setDisable(!enabled || busy || signedIn);
        driveSignOutButton.setDisable(!enabled || busy || !signedIn);
        driveSyncButton.setDisable(!enabled || busy || !signedIn || syncCheckInFlight || conflict);
        driveDownloadButton.setDisable(!enabled || busy || !signedIn);
        saveLocallyButton.setDisable(driveActionInFlight);
    }
    
    private VBox createProfileSummarySection() {
        VBox section = new VBox(15);
        section.getStyleClass().add("section-card");
        
        Label sectionTitle = new Label("Overall Performance");
        sectionTitle.setGraphic(TaskStyleUtils.iconLabel("\u25AA", 18));
        TaskStyleUtils.fontBold(sectionTitle, 18);
        
        // Profile summary with dynamic content
        profileSummaryLabel = new Label();
        TaskStyleUtils.fontNormal(profileSummaryLabel, 14);
        profileSummaryLabel.setWrapText(true);
        
        // Productivity rating bar
        VBox productivityBox = new VBox(8);
        Label productivityTitle = new Label("Overall Productivity Rating:");
        TaskStyleUtils.fontSemiBold(productivityTitle, 12);
        
        productivityRating = new ProgressBar(0.75); // Will be updated dynamically
        productivityRating.setPrefWidth(300);
        productivityRating.setPrefHeight(20);
        productivityRating.setStyle("-fx-accent: " + TaskStyleUtils.COLOR_PRIMARY + ";");
        
        productivityLabel = new Label("Good (75%)");
        TaskStyleUtils.fontBold(productivityLabel, 12);
        TaskStyleUtils.textColor(productivityLabel, TaskStyleUtils.COLOR_PRIMARY);
        
        productivityBox.getChildren().addAll(productivityTitle, productivityRating, productivityLabel);
        
        section.getChildren().addAll(sectionTitle, profileSummaryLabel, productivityBox);
        return section;
    }
    
    private HBox createStatsSection() {
        HBox section = new HBox(15);
        section.setAlignment(Pos.CENTER);
        
        statsContainer = new VBox(15);
        HBox.setHgrow(statsContainer, Priority.ALWAYS);
        
        section.getChildren().add(statsContainer);
        return section;
    }
    
    private VBox createGoalHistorySection() {
        VBox section = new VBox(15);
        section.getStyleClass().add("section-card");
        
        HBox header = new HBox(15);
        header.setAlignment(Pos.CENTER_LEFT);
        
        Label sectionTitle = new Label("Goal History");
        sectionTitle.setGraphic(TaskStyleUtils.iconLabel("\u2666", 18));
        TaskStyleUtils.fontBold(sectionTitle, 18);
        
        goalHistoryCountLabel = new Label();
        TaskStyleUtils.fontNormal(goalHistoryCountLabel, 14);
        TaskStyleUtils.textColor(goalHistoryCountLabel, TaskStyleUtils.COLOR_MUTED);
        
        Button viewAllBtn = new Button("» View All Goals");
        viewAllBtn.getStyleClass().add("btn-success");
        viewAllBtn.setOnAction(e -> showAllGoalsDialog());
        
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        
        header.getChildren().addAll(sectionTitle, goalHistoryCountLabel, spacer, viewAllBtn);
        
        recentGoalsContainer = new VBox(8);
        section.getChildren().addAll(header, recentGoalsContainer);
        return section;
    }

    private void updateGoalHistorySection(List<StudyGoal> goals) {
        List<StudyGoal> allGoals = goals.stream()
                .sorted(goalHistoryComparator("Newest first"))
                .collect(Collectors.toList());
        cachedGoalHistory = allGoals;

        long achievedCount = allGoals.stream().filter(StudyGoal::isAchieved).count();
        long failedCount = allGoals.stream().filter(StudyGoal::isFailed).count();
        long droppedCount = allGoals.stream().filter(StudyGoal::isDroppedAttempt).count();
        long activeCount = allGoals.stream()
                .filter(goal -> goal.getAttemptOutcome() == StudyGoal.AttemptOutcome.PENDING && !goal.isDropped())
                .count();
        goalHistoryCountLabel.setText("(" + achievedCount + " achieved, "
                + failedCount + " missed, " + droppedCount + " dropped, " + activeCount + " active)");

        recentGoalsContainer.getChildren().clear();
        List<StudyGoal> recentGoals = allGoals.stream().limit(5).toList();
        if (recentGoals.isEmpty()) {
            Label noGoalsLabel = new Label("No goals recorded yet.");
            TaskStyleUtils.fontNormal(noGoalsLabel, 12);
            TaskStyleUtils.textColor(noGoalsLabel, TaskStyleUtils.COLOR_MUTED);
            noGoalsLabel.setPadding(new Insets(10, 0, 0, 0));
            recentGoalsContainer.getChildren().add(noGoalsLabel);
        } else {
            Label recentLabel = new Label("Recent Goal Activity:");
            TaskStyleUtils.fontSemiBold(recentLabel, 12);
            recentGoalsContainer.getChildren().add(recentLabel);
            for (StudyGoal goal : recentGoals) {
                recentGoalsContainer.getChildren().add(createGoalHistoryItem(goal, false));
            }
            if (allGoals.size() > 5) {
                Label moreLabel = new Label("... and " + (allGoals.size() - 5)
                        + " more. Click 'View All Goals' to filter and sort them.");
                TaskStyleUtils.fontItalic(moreLabel, 11);
                TaskStyleUtils.textColor(moreLabel, TaskStyleUtils.COLOR_MUTED);
                recentGoalsContainer.getChildren().add(moreLabel);
            }
        }
    }
    
    private HBox createGoalHistoryItem(StudyGoal goal, boolean detailed) {
        return createGoalHistoryItem(goal, detailed, null);
    }

    private HBox createGoalHistoryItem(StudyGoal goal, boolean detailed, Runnable onBeforeOpenTask) {
        HBox item = new HBox(10);
        item.setAlignment(Pos.CENTER_LEFT);
        item.setPadding(detailed ? new Insets(10, 15, 10, 15) : new Insets(8, 12, 8, 12));
        item.setStyle("-fx-background-color: " + goalHistoryBackground(goal)
                + "; -fx-background-radius: " + (detailed ? "8" : "5")
                + "; -fx-border-color: " + goalHistoryColor(goal)
                + "; -fx-border-radius: " + (detailed ? "8" : "5")
                + "; -fx-border-width: 1;");

        Label statusIcon = new Label(goalHistoryIcon(goal));
        TaskStyleUtils.fontEmoji(statusIcon, detailed ? 16 : 14);
        TaskStyleUtils.textColor(statusIcon, goalHistoryColor(goal));

        VBox textContainer = new VBox(detailed ? 4 : 2);
        HBox.setHgrow(textContainer, Priority.ALWAYS);
        
        Label descLabel = new Label(goal.getDescription());
        TaskStyleUtils.fontNormal(descLabel, detailed ? 13 : 12);
        descLabel.setWrapText(true);
        
        HBox detailsBox = new HBox(15);
        detailsBox.setAlignment(Pos.CENTER_LEFT);

        Label dateLabel = new Label(goalHistoryDateText(goal, detailed));
        TaskStyleUtils.fontNormal(dateLabel, detailed ? 11 : 10);
        TaskStyleUtils.textColor(dateLabel, TaskStyleUtils.COLOR_MUTED);

        Label attemptLabel = new Label("Attempt " + goal.getAttemptNumber());
        TaskStyleUtils.fontNormal(attemptLabel, detailed ? 11 : 10);
        TaskStyleUtils.textColor(attemptLabel, goalHistoryColor(goal));
        
        detailsBox.getChildren().addAll(dateLabel, attemptLabel);
        if (goal.getTaskId() != null && !goal.getTaskId().isBlank() && appNavigator != AppNavigator.noOp()) {
            Hyperlink openTaskLink = new Hyperlink("Open task");
            openTaskLink.setPadding(Insets.EMPTY);
            TaskStyleUtils.fontSemiBold(openTaskLink, detailed ? 11 : 10);
            openTaskLink.setOnAction(e -> {
                if (onBeforeOpenTask != null) {
                    onBeforeOpenTask.run();
                }
                appNavigator.openTask(goal.getTaskId());
            });
            detailsBox.getChildren().add(openTaskLink);
        }
        textContainer.getChildren().addAll(descLabel, detailsBox);
        
        item.getChildren().addAll(statusIcon, textContainer);
        return item;
    }
    
    private void showAllGoalsDialog() {
        Dialog<Void> dialog = new Dialog<>();
        dialog.initOwner(this.getScene() != null ? this.getScene().getWindow() : null);
        dialog.setTitle("All Goals");
        dialog.setHeaderText("\u2666 Goal History");
        if (themeManager != null) {
            themeManager.styleDialogPane(dialog.getDialogPane());
        }
        
        VBox content = new VBox(12);
        content.setPadding(new Insets(20));
        content.setPrefWidth(720);
        content.setPrefHeight(560);
        
        List<StudyGoal> allGoals = !cachedGoalHistory.isEmpty() ? cachedGoalHistory : studyService.getStudyGoals();
        
        if (allGoals.isEmpty()) {
            Label noGoalsLabel = new Label("No goals recorded yet.");
            TaskStyleUtils.fontNormal(noGoalsLabel, 14);
            TaskStyleUtils.textColor(noGoalsLabel, TaskStyleUtils.COLOR_MUTED);
            noGoalsLabel.setWrapText(true);
            noGoalsLabel.setTextAlignment(javafx.scene.text.TextAlignment.CENTER);
            noGoalsLabel.setPadding(new Insets(50, 20, 50, 20));
            content.getChildren().add(noGoalsLabel);
        } else {
            HBox controls = new HBox(10);
            controls.setAlignment(Pos.CENTER_LEFT);

            ComboBox<String> filterCombo = new ComboBox<>();
            filterCombo.getItems().addAll("All goals", "Achieved", "Missed", "Dropped", "Active / pending");
            filterCombo.setValue("All goals");

            ComboBox<String> sortCombo = new ComboBox<>();
            sortCombo.getItems().addAll("Newest first", "Oldest first", "Status", "Attempt number", "Description");
            sortCombo.setValue("Newest first");

            Label totalLabel = new Label();
            TaskStyleUtils.fontBold(totalLabel, 14);

            controls.getChildren().addAll(new Label("Show:"), filterCombo, new Label("Sort:"), sortCombo, totalLabel);
            
            ScrollPane scrollPane = new ScrollPane();
            VBox goalsContainer = new VBox(8);
            goalsContainer.setPadding(new Insets(10));

            scrollPane.setContent(goalsContainer);
            scrollPane.setFitToWidth(true);
            scrollPane.setPrefHeight(430);

            Runnable refresh = () -> populateGoalHistoryDialog(
                    goalsContainer, totalLabel, allGoals, filterCombo.getValue(), sortCombo.getValue(), dialog::close);
            filterCombo.setOnAction(e -> refresh.run());
            sortCombo.setOnAction(e -> refresh.run());
            refresh.run();

            content.getChildren().addAll(controls, scrollPane);
        }
        
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        dialog.getDialogPane().setMinSize(740, 600);
        dialog.setResizable(true);

        dialog.setOnShown(e -> {
            dialog.setWidth(760);
            dialog.setHeight(620);
        });

        dialog.showAndWait();
    }

    private void populateGoalHistoryDialog(VBox goalsContainer, Label totalLabel,
                                           List<StudyGoal> allGoals, String filter, String sort,
                                           Runnable onBeforeOpenTask) {
        goalsContainer.getChildren().clear();
        List<StudyGoal> visibleGoals = allGoals.stream()
            .filter(goal -> matchesGoalHistoryFilter(goal, filter))
            .sorted(goalHistoryComparator(sort))
            .collect(Collectors.toList());

        totalLabel.setText("(" + visibleGoals.size() + " shown)");

        if (visibleGoals.isEmpty()) {
            Label emptyLabel = new Label("No goals match this filter.");
            TaskStyleUtils.fontNormal(emptyLabel, 13);
            TaskStyleUtils.textColor(emptyLabel, TaskStyleUtils.COLOR_MUTED);
            emptyLabel.setPadding(new Insets(30));
            goalsContainer.getChildren().add(emptyLabel);
            return;
        }

        for (StudyGoal goal : visibleGoals) {
            goalsContainer.getChildren().add(createGoalHistoryItem(goal, true, onBeforeOpenTask));
        }
    }

    private boolean matchesGoalHistoryFilter(StudyGoal goal, String filter) {
        return switch (filter) {
            case "Achieved" -> goal.isAchieved();
            case "Missed" -> goal.isFailed();
            case "Dropped" -> goal.isDropped() || goal.isDroppedAttempt();
            case "Active / pending" -> goal.getAttemptOutcome() == StudyGoal.AttemptOutcome.PENDING && !goal.isDropped();
            default -> true;
        };
    }

    private Comparator<StudyGoal> goalHistoryComparator(String sort) {
        return switch (sort) {
            case "Oldest first" -> Comparator
                .comparing(StudyGoal::getDate)
                .thenComparingInt(StudyGoal::getAttemptNumber)
                .thenComparing(goal -> safeText(goal.getDescription()), String.CASE_INSENSITIVE_ORDER);
            case "Attempt number" -> Comparator
                .comparingInt(StudyGoal::getAttemptNumber).reversed()
                .thenComparing(StudyGoal::getDate, Comparator.reverseOrder())
                .thenComparing(goal -> safeText(goal.getDescription()), String.CASE_INSENSITIVE_ORDER);
            case "Status" -> Comparator
                .comparingInt(this::goalHistoryStatusRank)
                .thenComparing(StudyGoal::getDate, Comparator.reverseOrder())
                .thenComparing(Comparator.comparingInt(StudyGoal::getAttemptNumber).reversed())
                .thenComparing(goal -> safeText(goal.getDescription()), String.CASE_INSENSITIVE_ORDER);
            case "Description" -> Comparator
                .comparing((StudyGoal goal) -> safeText(goal.getDescription()), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(StudyGoal::getDate, Comparator.reverseOrder())
                .thenComparing(Comparator.comparingInt(StudyGoal::getAttemptNumber).reversed());
            default -> Comparator
                .comparing(StudyGoal::getDate, Comparator.reverseOrder())
                .thenComparing(Comparator.comparingInt(StudyGoal::getAttemptNumber).reversed())
                .thenComparing(goal -> safeText(goal.getDescription()), String.CASE_INSENSITIVE_ORDER);
        };
    }

    private int goalHistoryStatusRank(StudyGoal goal) {
        if (goal.isFailed()) {
            return 0;
        }
        if (goal.isAchieved()) {
            return 1;
        }
        return 2;
    }

    private String goalHistoryIcon(StudyGoal goal) {
        if (goal.isDroppedAttempt()) {
            return "−";
        }
        if (goal.isAchieved()) {
            return "\u2713";
        }
        if (goal.isFailed()) {
            return "\u2715";
        }
        return "\u25CB";
    }

    private String goalHistoryColor(StudyGoal goal) {
        if (goal.isDroppedAttempt()) {
            return TaskStyleUtils.COLOR_MUTED;
        }
        if (goal.isAchieved()) {
            return TaskStyleUtils.COLOR_SUCCESS;
        }
        if (goal.isFailed()) {
            return TaskStyleUtils.OVERDUE_COLOR;
        }
        return TaskStyleUtils.COLOR_PRIMARY;
    }

    private String goalHistoryBackground(StudyGoal goal) {
        if (goal.isDroppedAttempt()) {
            return TaskStyleUtils.TINT_NEUTRAL;
        }
        if (goal.isAchieved()) {
            return TaskStyleUtils.TINT_SUCCESS;
        }
        if (goal.isFailed()) {
            return TaskStyleUtils.TINT_DANGER;
        }
        return TaskStyleUtils.TINT_PRIMARY;
    }

    private String goalHistoryDateText(StudyGoal goal, boolean detailed) {
        String date = goal.getDate().format(DateTimeFormatter.ofPattern(
                detailed ? "EEE, MMM dd, yyyy" : "MMM dd, yyyy"));
        if (goal.isAchieved()) {
            return "Achieved on " + date;
        }
        if (goal.isDroppedAttempt()) {
            return "Dropped attempt · planned for " + date;
        }
        if (goal.isFailed()) {
            return "Missed on " + date + (goal.isDropped() ? " · goal dropped" : "");
        }
        return "Planned for " + date;
    }

    private String safeText(String text) {
        return text == null ? "" : text;
    }
    
    private VBox createChartsSection() {
        VBox section = new VBox(20);
        
        chartsContainer = new VBox(20);
        section.getChildren().add(chartsContainer);
        
        return section;
    }
    
    private VBox createStatCard(String title, String value, String subtitle, String color) {
        VBox card = new VBox(8);
        card.setPrefWidth(200);
        card.setPrefHeight(120);
        card.setAlignment(Pos.CENTER);
        card.getStyleClass().add("stat-card");
        card.setStyle("-fx-border-color: " + color + ";");
        
        Label titleLabel = new Label(title);
        TaskStyleUtils.fontBold(titleLabel, 12);
        TaskStyleUtils.textColor(titleLabel, TaskStyleUtils.COLOR_MUTED);
        
        Label valueLabel = new Label(value);
        TaskStyleUtils.fontBold(valueLabel, 24);
        TaskStyleUtils.textColor(valueLabel, color);
        
        Label subtitleLabel = new Label(subtitle);
        TaskStyleUtils.fontNormal(subtitleLabel, 10);
        TaskStyleUtils.textColor(subtitleLabel, TaskStyleUtils.COLOR_MUTED);
        subtitleLabel.setWrapText(true);
        subtitleLabel.setTextAlignment(javafx.scene.text.TextAlignment.CENTER);
        
        card.getChildren().addAll(titleLabel, valueLabel, subtitleLabel);
        return card;
    }
    
    private void updateStatsCards(ScoreBreakdown score, int streak) {
        try {

            // Create stat cards
            HBox row1 = new HBox(15);
            row1.setAlignment(Pos.CENTER);

            VBox sessionsCard = createStatCard("Sessions", String.valueOf(score.sessions()),
                    "Study sessions, last " + SCORE_WINDOW_DAYS + " days", TaskStyleUtils.COLOR_PRIMARY);
            VBox hoursCard = createStatCard("Hours Logged", String.format("%.1f", score.minutes() / 60.0),
                    "Total time spent", TaskStyleUtils.COLOR_DANGER);
            VBox pointsCard = createStatCard("Points Earned", String.valueOf(score.points()),
                    "Sessions + goals + task timeliness", TaskStyleUtils.COLOR_WARNING);
            VBox focusCard = createStatCard("Avg Focus", String.format("%.1f/5", score.avgFocus()),
                    "Concentration level", TaskStyleUtils.COLOR_PURPLE);

            row1.getChildren().addAll(sessionsCard, hoursCard, pointsCard, focusCard);

            HBox row2 = new HBox(15);
            row2.setAlignment(Pos.CENTER);

            VBox goalsCard = createStatCard("Goal Net", String.format("%+d", score.netGoals()),
                    "Achieved minus missed, last " + SCORE_WINDOW_DAYS + " days", TaskStyleUtils.COLOR_SUCCESS);
            VBox tasksCard = createStatCard("Tasks Done", String.valueOf(score.tasksCompleted()),
                    "Without subtasks, last " + SCORE_WINDOW_DAYS + " days", TaskStyleUtils.COLOR_SUCCESS);
            VBox efficiencyCard = createStatCard("Efficiency",
                    String.format("%.1f", score.pointsPerHour()),
                    "Points per hour", TaskStyleUtils.COLOR_PURPLE);
            VBox streakCard = createStatCard("Study Streak", streak + (streak == 1 ? " day" : " days"),
                    "Consecutive days (off days skipped)", TaskStyleUtils.COLOR_ORANGE);

            row2.getChildren().addAll(goalsCard, tasksCard, efficiencyCard, streakCard);
            
            statsContainer.getChildren().clear();
            statsContainer.getChildren().addAll(row1, row2);
            
        } catch (Exception e) {
            logger.warn("Error updating stats cards", e);
            statsContainer.getChildren().clear();
            Label errorLabel = new Label("Unable to load statistics");
            TaskStyleUtils.textColor(errorLabel, TaskStyleUtils.COLOR_DANGER);
            statsContainer.getChildren().add(errorLabel);
        }
    }
    
    private void updateCharts(Map<LocalDate, List<StudySession>> sessionsByDate) {
        try {
            // Charts plot raw per-day values, including days marked off - only the
            // aggregate scores above exclude them.
            chartsContainer.getChildren().clear();
            
            // Focus level trend chart
            LineChart<String, Number> focusChart = createFocusTrendChart(sessionsByDate);
            VBox focusChartBox = new VBox(10);
            focusChartBox.getStyleClass().add("section-card");
            focusChartBox.setPadding(new Insets(15));
            Label focusChartTitle = new Label("Focus Level Trend (Last 14 Days)");
            focusChartTitle.setGraphic(TaskStyleUtils.iconLabel("\u2191", 16));
            TaskStyleUtils.fontBold(focusChartTitle, 16);
            focusChartBox.getChildren().addAll(focusChartTitle, focusChart);
            
            // Daily productivity chart
            BarChart<String, Number> productivityChart = createDailyProductivityChart(sessionsByDate);
            VBox productivityChartBox = new VBox(10);
            productivityChartBox.getStyleClass().add("section-card");
            productivityChartBox.setPadding(new Insets(15));
            Label productivityChartTitle = new Label("Daily Study Time (Last 7 Days)");
            productivityChartTitle.setGraphic(TaskStyleUtils.iconLabel("\u25AA", 16));
            TaskStyleUtils.fontBold(productivityChartTitle, 16);
            productivityChartBox.getChildren().addAll(productivityChartTitle, productivityChart);
            
            chartsContainer.getChildren().addAll(focusChartBox, productivityChartBox);
            
        } catch (Exception e) {
            logger.warn("Error creating charts", e);
            Label errorLabel = new Label("Unable to load charts");
            TaskStyleUtils.textColor(errorLabel, TaskStyleUtils.COLOR_DANGER);
            chartsContainer.getChildren().add(errorLabel);
        }
    }
    
    private LineChart<String, Number> createFocusTrendChart(Map<LocalDate, List<StudySession>> sessionsMap) {
        CategoryAxis xAxis = new CategoryAxis();
        NumberAxis yAxis = new NumberAxis(1, 5, 1);
        yAxis.setLabel("Focus Level");
        xAxis.setLabel("Date");
        
        LineChart<String, Number> chart = new LineChart<>(xAxis, yAxis);
        chart.setPrefHeight(300);
        chart.setLegendVisible(false);
        
        XYChart.Series<String, Number> series = new XYChart.Series<>();
        series.setName("Focus Level");
        
        for (int i = 13; i >= 0; i--) {
            LocalDate date = dateTimeService.getCurrentDate().minusDays(i);
            List<StudySession> sessions = sessionsMap.getOrDefault(date, List.of());
            if (sessions.isEmpty()) {
                continue;
            }
            double avgFocus = sessions.stream().mapToInt(StudySession::getFocusLevel).average().orElse(0);
            if (avgFocus <= 0) {
                continue;
            }
            String dateStr = date.format(DateTimeFormatter.ofPattern("MM/dd"));
            series.getData().add(new XYChart.Data<>(dateStr, avgFocus));
        }
        
        chart.getData().add(series);
        return chart;
    }
    
    private BarChart<String, Number> createDailyProductivityChart(Map<LocalDate, List<StudySession>> sessionsMap) {
        CategoryAxis xAxis = new CategoryAxis();
        NumberAxis yAxis = new NumberAxis();
        yAxis.setLabel("Study Time (hours)");
        xAxis.setLabel("Date");
        
        BarChart<String, Number> chart = new BarChart<>(xAxis, yAxis);
        chart.setPrefHeight(300);
        chart.setLegendVisible(false);
        
        XYChart.Series<String, Number> series = new XYChart.Series<>();
        series.setName("Study Hours");
        
        for (int i = 6; i >= 0; i--) {
            LocalDate date = dateTimeService.getCurrentDate().minusDays(i);
            List<StudySession> sessions = sessionsMap.getOrDefault(date, List.of());
            
            double totalHours = sessions.stream().mapToInt(StudySession::getDurationMinutes).sum() / 60.0;
            
            String dateStr = date.format(DateTimeFormatter.ofPattern("MM/dd"));
            series.getData().add(new XYChart.Data<>(dateStr, totalHours));
        }
        
        chart.getData().add(series);
        return chart;
    }
    
    private void updateProfileSummary(ScoreBreakdown score) {
        try {
            if (!score.hasActivity()) {
                profileSummaryLabel.setText("Welcome to StudySync! Start your first study session to see your progress here.");
                productivityRating.setProgress(0);
                productivityLabel.setText("No data yet");
                return;
            }

            double productivityScore = score.productivity();
            productivityRating.setProgress(productivityScore / 100.0);

            String rating;
            String color;
            if (productivityScore >= 80) {
                rating = "Excellent";
                color = TaskStyleUtils.COLOR_SUCCESS;
            } else if (productivityScore >= 60) {
                rating = "Good";
                color = TaskStyleUtils.COLOR_PRIMARY;
            } else if (productivityScore >= 40) {
                rating = "Fair";
                color = TaskStyleUtils.COLOR_WARNING;
            } else {
                rating = "Needs Improvement";
                color = TaskStyleUtils.COLOR_DANGER;
            }

            productivityRating.setStyle("-fx-accent: " + color + ";");
            productivityLabel.setText(rating + " (" + Math.round(productivityScore) + "%)");
            TaskStyleUtils.textColor(productivityLabel, color);

            String summary = String.format(
                "Over the last " + SCORE_WINDOW_DAYS + " days, you've logged %d session%s totaling %.1f hours. " +
                "Your average focus level is %.1f/5. Keep up the great work and continue building your study habits!",
                score.sessions(), score.sessions() == 1 ? "" : "s", score.minutes() / 60.0, score.avgFocus()
            );

            int offDays = SCORE_WINDOW_DAYS - score.scoringDays();
            if (offDays > 0) {
                summary += String.format(" %d day%s marked off in this period %s excluded from these scores.",
                        offDays, offDays == 1 ? "" : "s", offDays == 1 ? "is" : "are");
            }

            profileSummaryLabel.setText(summary);

        } catch (Exception e) {
            logger.warn("Error updating profile summary", e);
            profileSummaryLabel.setText("Unable to load profile summary.");
        }
    }

    private record AnalyticsPayload(ScoringService.ProfileSnapshot snapshot, List<StudyGoal> goals) {
    }

    /** Reloads stats, goal history, and charts without triggering Google Drive network checks. */
    public void refreshAnalyticsOnly() {
        int generation = ++analyticsLoadGeneration;
        analyticsLoadingLabel.setVisible(true);
        analyticsLoadingLabel.setManaged(true);
        CompletableFuture.supplyAsync(() -> new AnalyticsPayload(
                        scoringService.loadProfileSnapshot(SCORE_WINDOW_DAYS),
                        studyService.getStudyGoals()), backgroundExecutor)
                .whenComplete((payload, error) -> Platform.runLater(() -> {
                    if (generation != analyticsLoadGeneration) {
                        return;
                    }
                    analyticsLoadingLabel.setVisible(false);
                    analyticsLoadingLabel.setManaged(false);
                    if (error != null || payload == null) {
                        logger.warn("Unable to load profile analytics", error);
                        profileSummaryLabel.setText("Unable to load profile analytics.");
                        return;
                    }
                    ScoreBreakdown score = payload.snapshot().score();
                    updateProfileSummary(score);
                    updateStatsCards(score, payload.snapshot().streak());
                    updateGoalHistorySection(payload.goals());
                    updateCharts(payload.snapshot().recentSessionsByDate());
                }));
    }

    @Override
    public void updateDisplay() {
        refreshAnalyticsOnly();
        refreshDriveSyncState();
    }
    
    @Override
    public Node getView() {
        return this;
    }
}
