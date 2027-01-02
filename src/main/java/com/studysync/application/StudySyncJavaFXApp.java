package com.studysync.application;

import com.studysync.StudySyncApplication;
import com.studysync.integration.drive.GoogleDriveService;
import com.studysync.presentation.ui.StudySyncUI;
import com.studysync.presentation.ui.ThemeManager;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ConfigurableApplicationContext;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * JavaFX Application class that integrates with Spring Boot dependency injection.
 */
public class StudySyncJavaFXApp extends Application {

    private static final Logger logger = LoggerFactory.getLogger(StudySyncJavaFXApp.class);

    private ConfigurableApplicationContext springContext;
    private StudySyncUI studySyncUI;
    private volatile boolean shutdownInProgress;
    private volatile boolean exitUploadInFlight;

    @Override
    public void init() {
        logger.info("Initializing JavaFX application with Spring integration");
        this.springContext = StudySyncApplication.getSpringContext();
        ThemeManager.loadBundledFontsOnce();
    }

    @Override
    public void start(final Stage primaryStage) {
        try {
            logger.info("Starting StudySync JavaFX application");

            studySyncUI = springContext.getBean(StudySyncUI.class);
            studySyncUI.setOnStagedDownloadRestart(() -> handleStagedDownloadRestart(primaryStage));
            studySyncUI.start(primaryStage, getHostServices());
            logger.info("StudySync application started successfully");

            primaryStage.setOnCloseRequest(event -> {
                logger.info("Application close requested, initiating shutdown check");
                event.consume();
                handleCloseRequest(primaryStage);
            });
        } catch (final Exception e) {
            logger.error("Failed to start JavaFX application", e);
            Platform.exit();
            StudySyncApplication.shutdown();
        }
    }

    private void handleCloseRequest(Stage primaryStage) {
        if (shutdownInProgress) {
            return;
        }
        if (exitUploadInFlight) {
            showInfoAlert(primaryStage, "Google Drive Upload In Progress",
                    "A Google Drive upload is still finishing in the background. "
                            + "Please wait for it to complete before closing StudySync.");
            return;
        }

        try {
            if (studySyncUI != null) {
                studySyncUI.saveWindowState(primaryStage);
                studySyncUI.handleWindowClose(
                        () -> continueExitAfterSessionCheck(primaryStage),
                        () -> promptActiveSessionOnClose(primaryStage),
                        () -> showErrorAlert(primaryStage,
                                "Some pending edits could not be saved. StudySync will stay open so you can retry."));
                return;
            }
            continueExitAfterSessionCheck(primaryStage);
        } catch (Exception e) {
            logger.error("Error during close request handling", e);
            showErrorAlert(primaryStage, "Unexpected error while closing the app. StudySync will stay open.");
        }
    }

    private void handleStagedDownloadRestart(Stage primaryStage) {
        if (shutdownInProgress || exitUploadInFlight) {
            showInfoAlert(primaryStage, "Restart Deferred",
                    "Another save or upload is already in progress. Please wait before restarting StudySync.");
            return;
        }
        try {
            if (studySyncUI != null) {
                studySyncUI.saveWindowState(primaryStage);
                studySyncUI.handleWindowClose(
                        () -> finalizeStagedDownloadRestart(primaryStage),
                        () -> promptActiveSessionOnClose(primaryStage),
                        () -> showErrorAlert(primaryStage,
                                "Some pending edits could not be saved. StudySync will stay open so you can retry."));
                return;
            }
            finalizeStagedDownloadRestart(primaryStage);
        } catch (Exception e) {
            logger.error("Error during staged download restart", e);
            showErrorAlert(primaryStage, "Unexpected error while preparing restart. StudySync will stay open.");
        }
    }

    private void finalizeStagedDownloadRestart(Stage primaryStage) {
        if (!flushPendingUiChanges(primaryStage)) {
            return;
        }
        GoogleDriveService driveService = springContext.getBean(GoogleDriveService.class);
        if (!driveService.saveLocally()) {
            showErrorAlert(primaryStage,
                    "Unable to save the current local database before restarting. StudySync will stay open so you can retry.");
            return;
        }
        StudySyncApplication.requestRestart();
        Platform.exit();
    }

    private StudySyncUI.ActiveSessionCloseChoice promptActiveSessionOnClose(Stage primaryStage) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.initOwner(primaryStage);
        alert.setTitle("Active Study Session");
        alert.setHeaderText("A study session is still running");
        alert.setContentText("Would you like to finish and log the session before exiting, "
                + "or keep it running so it resumes on your next launch?");
        if (studySyncUI != null) {
            studySyncUI.styleDialogPane(alert.getDialogPane());
        }

        ButtonType stopAndFinish = new ButtonType("Stop & Finish");
        ButtonType keepRunning = new ButtonType("Keep Running & Exit");
        ButtonType cancel = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(stopAndFinish, keepRunning, cancel);

        Optional<ButtonType> result = alert.showAndWait();
        if (result.isEmpty() || result.get() == cancel) {
            return StudySyncUI.ActiveSessionCloseChoice.CANCEL;
        }
        return result.get() == stopAndFinish
                ? StudySyncUI.ActiveSessionCloseChoice.STOP_AND_FINISH
                : StudySyncUI.ActiveSessionCloseChoice.KEEP_RUNNING;
    }

    private void continueExitAfterSessionCheck(Stage primaryStage) {
        try {
            GoogleDriveService driveService = springContext.getBean(GoogleDriveService.class);

            if (!driveService.isSignedIn()) {
                if (!flushPendingUiChanges(primaryStage)) {
                    return;
                }
                if (driveService.saveLocally()) {
                    Platform.exit();
                } else {
                    showErrorAlert(primaryStage, "Unable to save the local database before exit. The app will stay open.");
                }
                return;
            }

            Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
            alert.initOwner(primaryStage);
            alert.setTitle("Exit StudySync");
            alert.setHeaderText("How would you like to exit?");
            alert.setContentText("Choose how to save your data before closing.");
            if (studySyncUI != null) {
                studySyncUI.styleDialogPane(alert.getDialogPane());
            }

            ButtonType buttonDrive = new ButtonType("Push to Drive & Exit");
            ButtonType buttonLocal = new ButtonType("Save Locally & Exit");
            ButtonType buttonNoSave = new ButtonType("Exit without Saving");
            ButtonType buttonCancel = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
            alert.getButtonTypes().setAll(buttonDrive, buttonLocal, buttonNoSave, buttonCancel);

            Optional<ButtonType> result = alert.showAndWait();
            if (result.isEmpty() || result.get() == buttonCancel) {
                logger.info("User cancelled exit");
                return;
            }

            if (result.get() == buttonDrive) {
                logger.info("User chose to push to Drive and exit");
                if (!flushPendingUiChanges(primaryStage)) {
                    return;
                }
                checkSyncAndUploadToDriveAndExit(primaryStage, driveService);
            } else if (result.get() == buttonLocal) {
                logger.info("User chose to save locally and exit");
                if (!flushPendingUiChanges(primaryStage)) {
                    return;
                }
                if (driveService.saveLocally()) {
                    Platform.exit();
                } else {
                    showErrorAlert(primaryStage, "Local save failed. StudySync will stay open so you can retry.");
                }
            } else if (result.get() == buttonNoSave) {
                logger.info("User chose to exit without saving");
                Platform.exit();
            }
        } catch (Exception e) {
            logger.error("Error during close request handling", e);
            showErrorAlert(primaryStage, "Unexpected error while closing the app. StudySync will stay open.");
        }
    }

    private boolean flushPendingUiChanges(Stage primaryStage) {
        if (studySyncUI == null || studySyncUI.flushPendingChanges()) {
            return true;
        }
        showErrorAlert(primaryStage,
                "Some pending edits could not be saved. StudySync will stay open so you can retry.");
        return false;
    }

    private void checkSyncAndUploadToDriveAndExit(Stage primaryStage, GoogleDriveService driveService) {
        shutdownInProgress = true;
        CompletableFuture.supplyAsync(driveService::checkSyncStatus)
                .orTimeout(30, TimeUnit.SECONDS)
                .whenComplete((status, error) -> Platform.runLater(() -> {
                    shutdownInProgress = false;
                    GoogleDriveService.SyncStatus effectiveStatus = (error != null || status == null)
                            ? GoogleDriveService.SyncStatus.UNKNOWN : status;
                    if (!effectiveStatus.isVerified()) {
                        showErrorAlert(primaryStage, "Could not verify the Google Drive database. Nothing was uploaded. "
                                + "Please retry or choose Save Locally & Exit.");
                        return;
                    }
                    if (effectiveStatus == GoogleDriveService.SyncStatus.CONFLICT
                            || effectiveStatus == GoogleDriveService.SyncStatus.DRIVE_NEWER) {
                        if (!confirmOverwriteNewerDriveOnExit(primaryStage, effectiveStatus)) {
                            return;
                        }
                    }
                    uploadToDriveAndExit(primaryStage, driveService);
                }));
    }

    private boolean confirmOverwriteNewerDriveOnExit(Stage primaryStage, GoogleDriveService.SyncStatus status) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.initOwner(primaryStage);
        alert.setTitle("Overwrite Newer Google Drive Database?");
        alert.setHeaderText(status == GoogleDriveService.SyncStatus.CONFLICT
                ? "Google Drive has newer changes that conflict with this device"
                : "Google Drive has a newer database");
        alert.setContentText("Uploading now will overwrite the newer database on Google Drive with this device's copy. "
                + "Cancel and download from the Profile window instead if you want to keep Drive's changes.");
        if (studySyncUI != null) {
            studySyncUI.styleDialogPane(alert.getDialogPane());
        }
        ButtonType overwrite = new ButtonType("Overwrite Drive & Exit");
        ButtonType cancel = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(overwrite, cancel);
        return alert.showAndWait().filter(overwrite::equals).isPresent();
    }

    private void uploadToDriveAndExit(Stage primaryStage, GoogleDriveService driveService) {
        shutdownInProgress = true;
        exitUploadInFlight = true;

        Alert progressAlert = new Alert(Alert.AlertType.INFORMATION);
        progressAlert.initOwner(primaryStage);
        progressAlert.setTitle("StudySync");
        progressAlert.setHeaderText("Uploading database to Google Drive");
        progressAlert.setContentText("StudySync will close after the upload completes. "
                + "Choose Keep App Open to dismiss this window and continue using StudySync.");
        ButtonType buttonKeepOpen = new ButtonType("Keep App Open", ButtonBar.ButtonData.CANCEL_CLOSE);
        progressAlert.getButtonTypes().setAll(buttonKeepOpen);
        if (studySyncUI != null) {
            studySyncUI.styleDialogPane(progressAlert.getDialogPane());
        }

        AtomicBoolean completionClosing = new AtomicBoolean();
        AtomicBoolean exitAbandoned = new AtomicBoolean();
        progressAlert.setOnHidden(event -> {
            if (!completionClosing.get()) {
                exitAbandoned.set(true);
                shutdownInProgress = false;
                logger.info("User kept StudySync open while the Drive upload finishes in the background");
            }
        });
        progressAlert.show();

        // The timeout backstop guarantees whenComplete fires even if the upload
        // hangs. The user can also dismiss the progress window without waiting.
        CompletableFuture.supplyAsync(driveService::uploadDatabaseSnapshot)
                .orTimeout(3, TimeUnit.MINUTES)
                .whenComplete((result, error) -> Platform.runLater(() -> {
                    exitUploadInFlight = false;
                    if (exitAbandoned.get()) {
                        if (studySyncUI != null && studySyncUI.getToastHost() != null) {
                            if (error != null || !Boolean.TRUE.equals(result)) {
                                studySyncUI.getToastHost().error("Background Google Drive upload failed.");
                            } else {
                                studySyncUI.getToastHost().success("Background Google Drive upload complete.");
                            }
                        }
                        return;
                    }
                    completionClosing.set(true);
                    progressAlert.close();
                    shutdownInProgress = false;

                    if (error != null) {
                        logger.error("Drive upload failed during shutdown", error);
                        showErrorAlert(primaryStage, "Google Drive upload failed or timed out. "
                                + "Your local database is saved, and StudySync will stay open so you can retry.");
                        return;
                    }
                    if (!Boolean.TRUE.equals(result)) {
                        showErrorAlert(primaryStage, "Google Drive upload failed. Your local database is saved, "
                                + "and StudySync will stay open so you can retry.");
                        return;
                    }

                    Platform.exit();
                }));
    }

    private void showInfoAlert(Stage owner, String header, String message) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.initOwner(owner);
        alert.setTitle("StudySync");
        alert.setHeaderText(header);
        alert.setContentText(message);
        if (studySyncUI != null) {
            studySyncUI.styleDialogPane(alert.getDialogPane());
        }
        alert.show();
    }

    private void showErrorAlert(Stage owner, String message) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.initOwner(owner);
        alert.setTitle("StudySync");
        alert.setHeaderText("Action failed");
        alert.setContentText(message);
        if (studySyncUI != null) {
            studySyncUI.styleDialogPane(alert.getDialogPane());
        }
        alert.show();
    }

    @Override
    public void stop() {
        logger.info("Stopping JavaFX application and cleaning up resources");
        if (studySyncUI != null) {
            studySyncUI.stopBackgroundTimers();
        }
        StudySyncApplication.shutdown();
    }
}
