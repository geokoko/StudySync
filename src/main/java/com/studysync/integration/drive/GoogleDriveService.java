package com.studysync.integration.drive;

import com.google.api.client.auth.oauth2.Credential;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * High-level service exposed to the rest of the application for Google sign-in and Drive synchronization.
 */
@Service
public class GoogleDriveService {

    private static final Logger logger = LoggerFactory.getLogger(GoogleDriveService.class);
    private static final long UPLOAD_FRESHNESS_TOLERANCE_MS = 5_000;
    private static final long DEFAULT_CHECKPOINT_DEBOUNCE_MS = 1_500;

    private final GoogleDriveSettings settings;
    private final GoogleCredentialManager credentialManager;
    private final GoogleDriveGateway gateway;
    private final DataSource dataSource;
    private final ScheduledExecutorService checkpointExecutor;
    private final boolean ownsCheckpointExecutor;
    private final long checkpointDebounceMs;
    /** Guards pending debounced checkpoint scheduling; never held during disk I/O so UI callers never block. */
    private final Object checkpointScheduleLock = new Object();
    /** Serializes CHECKPOINT SYNC execution so background and synchronous flushes never overlap. */
    private final Object checkpointExecutionLock = new Object();
    private ScheduledFuture<?> pendingCheckpoint;
    private long checkpointScheduleGeneration = 0L;
    private volatile boolean checkpointShutdown = false;
    private volatile Credential activeCredential;
    private volatile String cachedAccountEmail;
    private final Object signInLock = new Object();
    private AtomicBoolean activeSignInToken;

    /** Tracks whether the local DB has been modified since the last upload to Drive. */
    private volatile boolean localDbDirty = false;
    private volatile long lastLocalMutationAt = 0L;
    /**
     * Guards paired reads/writes of localDbDirty + lastLocalMutationAt, so the
     * upload thread's compare-and-clear cannot interleave with a concurrent
     * markLocalDbDirty(). Deliberately not the service monitor — that is held
     * for the whole network upload and would stall every mutation.
     */
    private final Object dirtyStateLock = new Object();
    /**
     * Monotonic count of markLocalDbDirty() calls, guarded by dirtyStateLock.
     * The upload fence compares generations rather than timestamps so two
     * mutations in the same millisecond can never tie the comparison.
     */
    private long localMutationGeneration = 0L;
    private final ThreadLocal<Integer> dirtyTrackingSuppressionDepth = ThreadLocal.withInitial(() -> 0);

    @Autowired
    public GoogleDriveService(GoogleDriveSettings settings,
                              GoogleCredentialManager credentialManager,
                              GoogleDriveGateway gateway,
                              DataSource dataSource) {
        this(settings, credentialManager, gateway, dataSource,
                Executors.newSingleThreadScheduledExecutor(runnable -> {
                    Thread thread = new Thread(runnable, "studysync-checkpoint");
                    thread.setDaemon(true);
                    return thread;
                }), true, DEFAULT_CHECKPOINT_DEBOUNCE_MS);
    }

    GoogleDriveService(GoogleDriveSettings settings,
                       GoogleCredentialManager credentialManager,
                       GoogleDriveGateway gateway,
                       DataSource dataSource,
                       ScheduledExecutorService checkpointExecutor,
                       long checkpointDebounceMs) {
        this(settings, credentialManager, gateway, dataSource, checkpointExecutor, false, checkpointDebounceMs);
    }

    private GoogleDriveService(GoogleDriveSettings settings,
                               GoogleCredentialManager credentialManager,
                               GoogleDriveGateway gateway,
                               DataSource dataSource,
                               ScheduledExecutorService checkpointExecutor,
                               boolean ownsCheckpointExecutor,
                               long checkpointDebounceMs) {
        this.settings = settings;
        this.credentialManager = credentialManager;
        this.gateway = gateway;
        this.dataSource = dataSource;
        this.checkpointExecutor = checkpointExecutor;
        this.ownsCheckpointExecutor = ownsCheckpointExecutor;
        this.checkpointDebounceMs = Math.max(0L, checkpointDebounceMs);
        restorePersistedDirtyState();

        if (settings != null && settings.isReady()) {
            this.activeCredential = loadStoredCredential();
            if (this.activeCredential != null) {
                this.cachedAccountEmail = gateway.fetchAccountEmail(activeCredential).orElse(null);
                if (this.cachedAccountEmail != null) {
                    logger.info("Loaded stored Google credentials for account: {}", cachedAccountEmail);
                } else {
                    logger.warn("Stored credential exists but failed to fetch account email");
                }
            } else {
                logger.info("No stored Google credentials found during initialization");
            }
        }
    }

    public boolean isIntegrationEnabled() {
        return settings != null && settings.isReady();
    }

    public boolean isSignedIn() {
        return activeCredential != null;
    }

    public Optional<String> getSignedInAccountEmail() {
        return Optional.ofNullable(cachedAccountEmail);
    }

    public Path getLocalDatabasePath() {
        Path configured = settings != null ? settings.localDatabasePath() : Path.of("data", "studysync.mv.db");
        return configured.toAbsolutePath();
    }

    public boolean isRestartSupported() {
        return "1".equals(System.getenv("STUDYSYNC_RESTARTABLE"));
    }

    public boolean hasPendingDownload() {
        return Files.exists(PendingDownloadSupport.pendingMetadataPath(getLocalDatabasePath()));
    }

    public boolean hasFailedPendingDownload() {
        return Files.exists(PendingDownloadSupport.failedPendingMetadataPath(getLocalDatabasePath()));
    }

    public synchronized boolean signInWithGoogle() {
        return signInWithGoogle(new AtomicBoolean(false));
    }

    /**
     * Runs interactive Google OAuth sign-in controlled by a per-attempt {@code cancelToken}
     * created before dispatching onto a worker thread so early cancellations before the worker
     * starts are never lost.
     */
    public synchronized boolean signInWithGoogle(AtomicBoolean cancelToken) {
        if (!isIntegrationEnabled()) {
            return false;
        }
        AtomicBoolean token = cancelToken != null ? cancelToken : new AtomicBoolean(false);
        synchronized (signInLock) {
            if (token.get()) {
                return false;
            }
            activeSignInToken = token;
        }
        Credential credential = null;
        try {
            credential = credentialManager.authorizeInteractively(token);
            if (credential == null || token.get()) {
                return false;
            }
            String email = gateway.fetchAccountEmail(credential).orElse(null);
            synchronized (signInLock) {
                if (token.get()) {
                    return false;
                }
                cachedAccountEmail = email;
                activeCredential = credential;
                activeSignInToken = null;
            }
            logger.info("Authenticated StudySync user with Google account {}", cachedAccountEmail);
            return true;
        } catch (IOException e) {
            if (token.get()) {
                logger.info("Google sign-in cancelled by user");
            } else {
                logger.error("Google sign-in failed: {}", e.getMessage());
            }
            return false;
        } finally {
            boolean discard;
            synchronized (signInLock) {
                discard = activeSignInToken != null && credential != null;
                activeSignInToken = null;
            }
            // Google's client persists the credential before the account lookup finishes.
            if (discard) {
                credentialManager.clearStoredCredentials();
            }
        }
    }

    /** Cancels an in-flight or queued interactive Google OAuth sign-in without waiting for the service lock. */
    public void cancelSignIn() {
        cancelSignIn(null);
    }

    /** Cancels a specific interactive sign-in attempt via its pre-created {@code cancelToken}. */
    public void cancelSignIn(AtomicBoolean cancelToken) {
        AtomicBoolean token;
        synchronized (signInLock) {
            token = cancelToken != null ? cancelToken : activeSignInToken;
            if (token == null) {
                return;
            }
            token.set(true);
        }
        if (credentialManager != null) {
            credentialManager.cancelInteractiveAuthorization(token);
        }
    }

    public synchronized void signOut() {
        if (!isIntegrationEnabled()) {
            return;
        }
        credentialManager.clearStoredCredentials();
        this.activeCredential = null;
        this.cachedAccountEmail = null;
        logger.info("Cleared Google Drive credentials for StudySync");
    }

    /**
     * Coalesces background {@code CHECKPOINT SYNC} flushes after committed writes so rapid UI
     * edits never block the JavaFX Application Thread on disk fsync. Synchronous callers
     * ({@link #saveLocally()}, Drive uploads, app shutdown) cancel any pending run and flush immediately.
     */
    public void scheduleLocalCheckpoint(String operation) {
        synchronized (checkpointScheduleLock) {
            if (checkpointShutdown) {
                return;
            }
            if (pendingCheckpoint != null) {
                pendingCheckpoint.cancel(false);
            }
            long scheduledGeneration = ++checkpointScheduleGeneration;
            pendingCheckpoint = checkpointExecutor.schedule(
                    () -> runScheduledCheckpoint(operation, scheduledGeneration),
                    checkpointDebounceMs, TimeUnit.MILLISECONDS);
        }
    }

    private void runScheduledCheckpoint(String operation, long scheduledGeneration) {
        synchronized (checkpointScheduleLock) {
            if (checkpointShutdown || scheduledGeneration != checkpointScheduleGeneration) {
                return;
            }
            pendingCheckpoint = null;
        }
        synchronized (checkpointExecutionLock) {
            if (checkpointShutdown) {
                return;
            }
            if (!executeCheckpointSync()) {
                logger.warn("Background local checkpoint failed after {}", operation);
            }
        }
    }

    /**
     * Flushes all in-memory H2 data to the .mv.db file on disk and verifies
     * that the file looks fresh enough to contain the latest committed writes.
     */
    public boolean saveLocally() {
        synchronized (checkpointScheduleLock) {
            if (pendingCheckpoint != null) {
                pendingCheckpoint.cancel(false);
                pendingCheckpoint = null;
            }
            checkpointScheduleGeneration++;
        }
        synchronized (checkpointExecutionLock) {
            return executeCheckpointSync();
        }
    }

    private boolean executeCheckpointSync() {
        Path localPath = getLocalDatabasePath();
        FileState beforeState = readFileState(localPath);

        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(true);
            try (Statement statement = connection.createStatement()) {
                statement.execute("CHECKPOINT SYNC");
            }
        } catch (Exception e) {
            logger.error("Local save failed (CHECKPOINT SYNC): {}", e.getMessage(), e);
            return false;
        }

        FileState afterState = readFileState(localPath);
        boolean fresh = verifyLocalDbFreshness(afterState);
        if (fresh) {
            logger.info("Local save completed — file before [exists={}, size={}, mtime={}] after [exists={}, size={}, mtime={}]",
                    beforeState.exists(), beforeState.sizeBytes(), beforeState.lastModified(),
                    afterState.exists(), afterState.sizeBytes(), afterState.lastModified());
            return true;
        }

        logger.error("Local save ran CHECKPOINT SYNC but the database file still looks stale "
                        + "(before [exists={}, size={}, mtime={}]; after [exists={}, size={}, mtime={}]; lastMutationAt={})",
                beforeState.exists(), beforeState.sizeBytes(), beforeState.lastModified(),
                afterState.exists(), afterState.sizeBytes(), afterState.lastModified(),
                lastLocalMutationAt > 0 ? Instant.ofEpochMilli(lastLocalMutationAt) : null);
        return false;
    }

    @PreDestroy
    public void shutdown() {
        synchronized (checkpointScheduleLock) {
            checkpointShutdown = true;
            if (pendingCheckpoint != null) {
                pendingCheckpoint.cancel(false);
                pendingCheckpoint = null;
            }
            checkpointScheduleGeneration++;
        }
        if (ownsCheckpointExecutor) {
            checkpointExecutor.shutdown();
            try {
                if (!checkpointExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                    checkpointExecutor.shutdownNow();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                checkpointExecutor.shutdownNow();
            }
        }
    }

    public synchronized boolean uploadDatabaseSnapshot() {
        Credential cred = activeCredential;
        if (!isIntegrationEnabled() || cred == null) {
            return false;
        }
        // Fence against writes that land any time after this point (during the
        // checkpoint, the upload, or after the UI timed out waiting): only clear
        // the dirty flag if no local mutation happened since. Captured BEFORE
        // checkpointing so a mutation racing the checkpoint keeps dirty=true —
        // at worst a redundant re-upload, never a silently lost edit.
        long generationAtUploadStart;
        synchronized (dirtyStateLock) {
            generationAtUploadStart = localMutationGeneration;
        }

        // Cancel pending debounced checkpoints and take an immutable temp copy of the
        // checkpointed .mv.db while holding checkpointExecutionLock, then release the lock
        // before network I/O so concurrent edits/checkpoints cannot tear the uploaded file.
        Path snapshotPath = createImmutableUploadSnapshot();
        if (snapshotPath == null) {
            logger.warn("Aborting Drive upload because the local database snapshot could not be prepared");
            return false;
        }

        try {
            boolean uploaded = gateway.uploadDatabaseToDrive(cred, snapshotPath);
            if (uploaded) {
                recordCurrentDriveRevision(cred, generationAtUploadStart);
            }
            return uploaded;
        } finally {
            try {
                Files.deleteIfExists(snapshotPath);
            } catch (IOException e) {
                logger.debug("Could not delete temporary Drive upload snapshot {}: {}", snapshotPath, e.getMessage());
            }
        }
    }

    private Path createImmutableUploadSnapshot() {
        synchronized (checkpointScheduleLock) {
            if (pendingCheckpoint != null) {
                pendingCheckpoint.cancel(false);
                pendingCheckpoint = null;
            }
            checkpointScheduleGeneration++;
        }
        synchronized (checkpointExecutionLock) {
            if (!executeCheckpointSync()) {
                return null;
            }
            Path localPath = getLocalDatabasePath();
            if (!Files.exists(localPath)) {
                return null;
            }
            Path snapshotPath = localPath.resolveSibling(
                    localPath.getFileName() + ".upload-" + UUID.randomUUID() + ".tmp");
            try {
                Files.copy(localPath, snapshotPath, StandardCopyOption.REPLACE_EXISTING);
                return snapshotPath;
            } catch (IOException e) {
                logger.error("Failed to copy checkpointed database for upload: {}", e.getMessage(), e);
                try {
                    Files.deleteIfExists(snapshotPath);
                } catch (IOException ignored) {
                    // best effort cleanup
                }
                return null;
            }
        }
    }

    public synchronized boolean stageDownloadFromDrive() {
        if (!isIntegrationEnabled() || activeCredential == null) {
            return false;
        }

        Path localPath = getLocalDatabasePath();
        Path partialPath = PendingDownloadSupport.pendingDatabasePartialPath(localPath);
        Path pendingPath = PendingDownloadSupport.pendingDatabasePath(localPath);
        Path metadataPath = PendingDownloadSupport.pendingMetadataPath(localPath);
        Path failedMetadataPath = PendingDownloadSupport.failedPendingMetadataPath(localPath);

        try {
            Files.deleteIfExists(partialPath);
            Optional<RemoteDatabaseSnapshot> snapshot = gateway.downloadDatabaseToPath(activeCredential, partialPath);
            if (snapshot.isEmpty()) {
                return false;
            }

            long sizeBytes = Files.size(partialPath);
            String sha256 = PendingDownloadSupport.sha256Hex(partialPath);
            PendingDownloadSupport.moveReplacing(partialPath, pendingPath);
            PendingDownloadMetadata metadata = new PendingDownloadMetadata(
                    snapshot.get().fileId(),
                    sizeBytes,
                    sha256,
                    snapshot.get().modifiedTimeEpochMillis(),
                    System.currentTimeMillis());
            PendingDownloadSupport.writeMetadata(metadataPath, metadata);
            Files.deleteIfExists(failedMetadataPath);
            logger.info("Staged Google Drive database download at {}", pendingPath);
            return true;
        } catch (Exception e) {
            logger.error("Failed to stage Google Drive database download", e);
            try {
                Files.deleteIfExists(partialPath);
            } catch (IOException suppressed) {
                e.addSuppressed(suppressed);
            }
            return false;
        }
    }

    public void markLocalDbDirty() {
        synchronized (dirtyStateLock) {
            if (dirtyTrackingSuppressionDepth.get() > 0) {
                return;
            }
            this.localDbDirty = true;
            this.lastLocalMutationAt = System.currentTimeMillis();
            this.localMutationGeneration++;
            persistDirtyState();
        }
    }

    public void runStartupMaintenanceWithoutDirtyTracking(final Runnable operation) {
        int previousDepth = dirtyTrackingSuppressionDepth.get();
        dirtyTrackingSuppressionDepth.set(previousDepth + 1);
        try {
            operation.run();
        } finally {
            if (previousDepth == 0) {
                dirtyTrackingSuppressionDepth.remove();
            } else {
                dirtyTrackingSuppressionDepth.set(previousDepth);
            }
        }
    }

    public boolean isLocalDbDirty() {
        return localDbDirty;
    }

    public enum SyncStatus {
        DISABLED,
        UP_TO_DATE,
        DRIVE_NEWER,
        LOCAL_NEWER,
        CONFLICT,
        UNKNOWN;

        public boolean isVerified() {
            return switch (this) {
                case UP_TO_DATE, DRIVE_NEWER, LOCAL_NEWER, CONFLICT -> true;
                case UNKNOWN, DISABLED -> false;
            };
        }
    }

    public SyncStatus checkSyncStatus() {
        Credential cred = activeCredential;
        if (!isIntegrationEnabled() || cred == null) {
            return SyncStatus.DISABLED;
        }
        try {
            Optional<Instant> remoteTime = gateway.getRemoteModifiedTime(cred);
            if (remoteTime.isEmpty()) {
                return localDbDirty ? SyncStatus.LOCAL_NEWER : SyncStatus.UP_TO_DATE;
            }

            Path localPath = getLocalDatabasePath();
            if (!Files.exists(localPath)) {
                return SyncStatus.DRIVE_NEWER;
            }

            Optional<DriveSyncState> knownState = DriveSyncStateStore.read(localPath);
            if (knownState.isEmpty()) {
                return localDbDirty ? SyncStatus.LOCAL_NEWER : SyncStatus.DRIVE_NEWER;
            }

            boolean localChangesPending = localDbDirty || knownState.get().localChangesPending();
            if (knownState.get().remoteModifiedTimeEpochMillis() == null) {
                return localChangesPending ? SyncStatus.CONFLICT : SyncStatus.DRIVE_NEWER;
            }
            long knownRemoteTime = knownState.get().remoteModifiedTimeEpochMillis();
            long currentRemoteTime = remoteTime.get().toEpochMilli();
            if (currentRemoteTime > knownRemoteTime) {
                return localChangesPending ? SyncStatus.CONFLICT : SyncStatus.DRIVE_NEWER;
            }
            if (knownRemoteTime > currentRemoteTime) {
                return SyncStatus.UNKNOWN;
            }
            if (localChangesPending) {
                return SyncStatus.LOCAL_NEWER;
            }
            return SyncStatus.UP_TO_DATE;
        } catch (Exception e) {
            logger.warn("Failed to check sync status: {}", e.getMessage());
            return SyncStatus.UNKNOWN;
        }
    }

    private void recordCurrentDriveRevision(final Credential cred, final long generationAtUploadStart) {
        try {
            Optional<Instant> remoteTime = gateway.getRemoteModifiedTime(cred);
            if (remoteTime.isEmpty()) {
                logger.warn("Drive upload succeeded but its revision could not be recorded locally");
                return;
            }
            synchronized (dirtyStateLock) {
                boolean localChangesPending = localMutationGeneration != generationAtUploadStart;
                DriveSyncStateStore.write(getLocalDatabasePath(),
                        new DriveSyncState(remoteTime.get().toEpochMilli(), localChangesPending));
                if (!localChangesPending) {
                    localDbDirty = false;
                    lastLocalMutationAt = 0L;
                }
            }
        } catch (Exception e) {
            logger.warn("Drive upload succeeded but recording its revision failed: {}", e.getMessage());
        }
    }

    private void restorePersistedDirtyState() {
        DriveSyncStateStore.read(getLocalDatabasePath())
                .filter(DriveSyncState::localChangesPending)
                .ifPresent(state -> localDbDirty = true);
    }

    private void persistDirtyState() {
        Optional<DriveSyncState> knownState = DriveSyncStateStore.read(getLocalDatabasePath());
        Long remoteModifiedTime = knownState
                .map(DriveSyncState::remoteModifiedTimeEpochMillis)
                .orElse(null);
        try {
            DriveSyncStateStore.write(getLocalDatabasePath(),
                    new DriveSyncState(remoteModifiedTime, true));
        } catch (IOException e) {
            logger.warn("Failed to persist pending local Drive changes: {}", e.getMessage());
        }
    }

    private boolean verifyLocalDbFreshness(FileState state) {
        if (!state.exists()) {
            return false;
        }
        if (lastLocalMutationAt <= 0L) {
            return true;
        }
        if (state.lastModified() == null) {
            return false;
        }
        return state.lastModified().toInstant().toEpochMilli() + UPLOAD_FRESHNESS_TOLERANCE_MS >= lastLocalMutationAt;
    }

    private FileState readFileState(Path localPath) {
        try {
            if (!Files.exists(localPath)) {
                return new FileState(false, -1L, null);
            }
            return new FileState(true, Files.size(localPath), Files.getLastModifiedTime(localPath));
        } catch (IOException e) {
            logger.warn("Failed to inspect database file {}: {}", localPath, e.getMessage());
            return new FileState(false, -1L, null);
        }
    }

    private Credential loadStoredCredential() {
        if (!isIntegrationEnabled()) {
            return null;
        }
        try {
            return credentialManager.loadStoredCredential();
        } catch (IOException e) {
            logger.warn("Cannot load stored Google credentials: {}", e.getMessage());
            return null;
        }
    }

    private record FileState(boolean exists, long sizeBytes, FileTime lastModified) {
    }
}
