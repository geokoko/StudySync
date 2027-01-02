package com.studysync.integration.drive;

import com.google.api.client.auth.oauth2.Credential;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sql.DataSource;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GoogleDriveServiceTest {

    private GoogleDriveService googleDriveService;
    private GoogleDriveGateway gateway;
    private GoogleDriveSettings settings;
    private GoogleCredentialManager credentialManager;
    private DataSource dataSource;
    private Statement statement;
    private Credential activeCredential;
    private Path localDatabasePath;

    @BeforeEach
    void setUp(@TempDir Path tempDir) throws Exception {
        localDatabasePath = tempDir.resolve("studysync.mv.db");
        Files.writeString(localDatabasePath, "initial");

        settings = new GoogleDriveSettings(
                true,
                "client-id",
                "client-secret",
                8888,
                "StudySync",
                "StudySync",
                "studysync.mv.db",
                localDatabasePath,
                localDatabasePath.getParent().resolve("credentials"));
        credentialManager = mock(GoogleCredentialManager.class);
        gateway = mock(GoogleDriveGateway.class);
        dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        statement = mock(Statement.class);

        when(credentialManager.loadStoredCredential()).thenReturn(null);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);

        googleDriveService = new GoogleDriveService(settings, credentialManager, gateway, dataSource);

        activeCredential = mock(Credential.class);
        setPrivateField(googleDriveService, "activeCredential", activeCredential);
    }

    @AfterEach
    void tearDown() {
        if (googleDriveService != null) {
            googleDriveService.shutdown();
        }
    }

    @Test
    void uploadDatabaseSnapshotAbortsWhenLocalFileStillLooksStale() throws Exception {
        Files.setLastModifiedTime(localDatabasePath, FileTime.from(Instant.now().minusSeconds(120)));
        setPrivateField(googleDriveService, "lastLocalMutationAt", System.currentTimeMillis());

        boolean uploaded = googleDriveService.uploadDatabaseSnapshot();

        assertEquals(false, uploaded);
        verify(gateway, never()).uploadDatabaseToDrive(eq(activeCredential), any(Path.class));
    }

    @Test
    void stageDownloadFromDriveWritesPendingDatabaseAndMetadata() throws Exception {
        when(gateway.downloadDatabaseToPath(any(), any())).thenAnswer(invocation -> {
            Path destination = invocation.getArgument(1);
            Files.writeString(destination, "downloaded-db");
            return Optional.of(new RemoteDatabaseSnapshot("drive-file", Files.size(destination), 123456789L));
        });

        boolean staged = googleDriveService.stageDownloadFromDrive();

        assertTrue(staged);
        Path pendingDatabase = PendingDownloadSupport.pendingDatabasePath(localDatabasePath);
        Path metadataPath = PendingDownloadSupport.pendingMetadataPath(localDatabasePath);
        assertTrue(Files.exists(pendingDatabase));
        assertTrue(Files.exists(metadataPath));
        PendingDownloadMetadata metadata = PendingDownloadSupport.readMetadata(metadataPath);
        assertEquals("drive-file", metadata.fileId());
        assertEquals(Files.size(pendingDatabase), metadata.sizeBytes());
        assertEquals(PendingDownloadSupport.sha256Hex(pendingDatabase), metadata.sha256());
    }

    @Test
    void checkSyncStatusReturnsConflictWhenLocalIsDirtyAndDriveIsNewer() throws Exception {
        Instant knownRemoteTime = Instant.now().minusSeconds(120);
        DriveSyncStateStore.write(localDatabasePath, new DriveSyncState(knownRemoteTime.toEpochMilli(), false));
        Files.setLastModifiedTime(localDatabasePath, FileTime.from(Instant.now()));
        setPrivateField(googleDriveService, "localDbDirty", true);
        when(gateway.getRemoteModifiedTime(activeCredential))
                .thenReturn(Optional.of(Instant.now().plusSeconds(120)));

        GoogleDriveService.SyncStatus status = googleDriveService.checkSyncStatus();

        assertEquals(GoogleDriveService.SyncStatus.CONFLICT, status);
    }

    @Test
    void checkSyncStatusIgnoresLocalFileTimestampWhenStoredDriveRevisionMatches() throws Exception {
        Instant remoteTime = Instant.now().minusSeconds(120);
        Files.setLastModifiedTime(localDatabasePath, FileTime.from(Instant.now().plusSeconds(120)));
        DriveSyncStateStore.write(localDatabasePath, new DriveSyncState(remoteTime.toEpochMilli(), false));
        when(gateway.getRemoteModifiedTime(activeCredential)).thenReturn(Optional.of(remoteTime));

        GoogleDriveService.SyncStatus status = googleDriveService.checkSyncStatus();

        assertEquals(GoogleDriveService.SyncStatus.UP_TO_DATE, status);
    }

    @Test
    void checkSyncStatusReturnsDriveNewerAgainstStoredRevisionDespiteNewLocalTimestamp() throws Exception {
        Instant knownRemoteTime = Instant.now().minusSeconds(240);
        Instant remoteTime = knownRemoteTime.plusMillis(1);
        Files.setLastModifiedTime(localDatabasePath, FileTime.from(Instant.now().plusSeconds(120)));
        DriveSyncStateStore.write(localDatabasePath, new DriveSyncState(knownRemoteTime.toEpochMilli(), false));
        when(gateway.getRemoteModifiedTime(activeCredential)).thenReturn(Optional.of(remoteTime));

        GoogleDriveService.SyncStatus status = googleDriveService.checkSyncStatus();

        assertEquals(GoogleDriveService.SyncStatus.DRIVE_NEWER, status);
    }

    @Test
    void checkSyncStatusIgnoresStartupMaintenanceMutations() throws Exception {
        Instant remoteTime = Instant.now().minusSeconds(120);
        DriveSyncStateStore.write(localDatabasePath, new DriveSyncState(remoteTime.toEpochMilli(), false));
        googleDriveService.runStartupMaintenanceWithoutDirtyTracking(googleDriveService::markLocalDbDirty);
        when(gateway.getRemoteModifiedTime(activeCredential)).thenReturn(Optional.of(remoteTime));

        GoogleDriveService.SyncStatus status = googleDriveService.checkSyncStatus();

        assertEquals(GoogleDriveService.SyncStatus.UP_TO_DATE, status);
    }

    @Test
    void localDirtyStateIsPersistedBeforeFirstDriveRevision() {
        googleDriveService.markLocalDbDirty();

        DriveSyncState state = DriveSyncStateStore.read(localDatabasePath).orElseThrow();
        assertEquals(null, state.remoteModifiedTimeEpochMillis());
        assertTrue(state.localChangesPending());
    }

    @Test
    void localDirtyStateSurvivesServiceRestart() throws Exception {
        Instant remoteTime = Instant.now().minusSeconds(120);
        DriveSyncStateStore.write(localDatabasePath,
                new DriveSyncState(remoteTime.toEpochMilli(), false));

        googleDriveService.markLocalDbDirty();

        assertTrue(DriveSyncStateStore.read(localDatabasePath).orElseThrow().localChangesPending());
        GoogleDriveService restartedService = new GoogleDriveService(
                settings, credentialManager, gateway, dataSource);
        setPrivateField(restartedService, "activeCredential", activeCredential);
        when(gateway.getRemoteModifiedTime(activeCredential)).thenReturn(Optional.of(remoteTime));
        assertTrue(restartedService.isLocalDbDirty());
        assertEquals(GoogleDriveService.SyncStatus.LOCAL_NEWER, restartedService.checkSyncStatus());
    }

    @Test
    void successfulUploadRecordsDriveRevisionAndClearsPersistedDirtyState() throws Exception {
        Instant previousRemoteTime = Instant.now().minusSeconds(120);
        Instant uploadedRemoteTime = Instant.now();
        DriveSyncStateStore.write(localDatabasePath,
                new DriveSyncState(previousRemoteTime.toEpochMilli(), false));
        googleDriveService.markLocalDbDirty();
        when(gateway.uploadDatabaseToDrive(eq(activeCredential), any(Path.class))).thenReturn(true);
        when(gateway.getRemoteModifiedTime(activeCredential)).thenReturn(Optional.of(uploadedRemoteTime));

        boolean uploaded = googleDriveService.uploadDatabaseSnapshot();

        DriveSyncState state = DriveSyncStateStore.read(localDatabasePath).orElseThrow();
        assertTrue(uploaded);
        assertEquals(uploadedRemoteTime.toEpochMilli(), state.remoteModifiedTimeEpochMillis());
        assertFalse(state.localChangesPending());
        assertFalse(googleDriveService.isLocalDbDirty());
    }

    @Test
    void uploadDatabaseSnapshotStreamsImmutableCopyAndCleansUpTempFile() throws Exception {
        Instant uploadedRemoteTime = Instant.now();
        AtomicReference<Path> uploadedPath = new AtomicReference<>();
        AtomicReference<String> uploadedContentDuringMutation = new AtomicReference<>();

        when(gateway.uploadDatabaseToDrive(eq(activeCredential), any(Path.class))).thenAnswer(invocation -> {
            Path snapshotPath = invocation.getArgument(1);
            uploadedPath.set(snapshotPath);
            // Simulate concurrent H2 writes to the live .mv.db while Drive upload is streaming.
            Files.writeString(localDatabasePath, "concurrent-live-write");
            uploadedContentDuringMutation.set(Files.readString(snapshotPath));
            return true;
        });
        when(gateway.getRemoteModifiedTime(activeCredential)).thenReturn(Optional.of(uploadedRemoteTime));

        boolean uploaded = googleDriveService.uploadDatabaseSnapshot();

        assertTrue(uploaded);
        assertNotNull(uploadedPath.get());
        assertNotEquals(localDatabasePath, uploadedPath.get(),
                "Drive upload must stream an immutable copy rather than the live H2 file");
        assertEquals("initial", uploadedContentDuringMutation.get(),
                "Concurrent writes to the live DB must not mutate the in-flight upload snapshot");
        assertFalse(Files.exists(uploadedPath.get()),
                "Temporary upload snapshot file must be deleted after upload finishes");
    }

    @Test
    void checkSyncStatusReturnsUnknownWhenMetadataLookupFailsWithIoException() throws Exception {
        Instant knownRemoteTime = Instant.now().minusSeconds(120);
        DriveSyncStateStore.write(localDatabasePath, new DriveSyncState(knownRemoteTime.toEpochMilli(), true));
        setPrivateField(googleDriveService, "localDbDirty", true);
        when(gateway.getRemoteModifiedTime(activeCredential)).thenThrow(new IOException("network unreachable"));

        GoogleDriveService.SyncStatus status = googleDriveService.checkSyncStatus();

        assertEquals(GoogleDriveService.SyncStatus.UNKNOWN, status);
    }

    @Test
    void preCancelledOAuthTokenAbortsImmediatelyWithoutLaunchingFlow() {
        GoogleCredentialManager realManager = new GoogleCredentialManager(settings);
        AtomicBoolean cancelledToken = new AtomicBoolean(true);

        IOException thrown = assertThrows(IOException.class,
                () -> realManager.authorizeInteractively(cancelledToken));
        assertTrue(thrown.getMessage().contains("cancelled"));
    }

    @Test
    void cancellationDuringAccountLookupDiscardsCredentialsBeforePublishingSignIn() throws Exception {
        setPrivateField(googleDriveService, "activeCredential", null);
        AtomicBoolean token = new AtomicBoolean();
        CountDownLatch lookupStarted = new CountDownLatch(1);
        CountDownLatch finishLookup = new CountDownLatch(1);
        when(credentialManager.authorizeInteractively(token)).thenReturn(activeCredential);
        when(gateway.fetchAccountEmail(activeCredential)).thenAnswer(invocation -> {
            lookupStarted.countDown();
            assertTrue(finishLookup.await(5, TimeUnit.SECONDS));
            return Optional.of("test@example.com");
        });

        var signIn = CompletableFuture.supplyAsync(() -> googleDriveService.signInWithGoogle(token));
        try {
            assertTrue(lookupStarted.await(5, TimeUnit.SECONDS));
            googleDriveService.cancelSignIn(token);
            assertFalse(googleDriveService.isSignedIn());
        } finally {
            finishLookup.countDown();
        }
        assertFalse(signIn.get(5, TimeUnit.SECONDS));
        assertFalse(googleDriveService.isSignedIn());
        assertTrue(googleDriveService.getSignedInAccountEmail().isEmpty());
        verify(credentialManager).clearStoredCredentials();
    }

    @Test
    void signInCanRetryAfterCancellationBetweenAuthorizationAndAccountLookup() throws Exception {
        setPrivateField(googleDriveService, "activeCredential", null);
        AtomicBoolean token = new AtomicBoolean();
        when(credentialManager.authorizeInteractively(any())).thenAnswer(invocation -> {
            googleDriveService.cancelSignIn();
            return activeCredential;
        }).thenReturn(activeCredential);
        when(gateway.fetchAccountEmail(activeCredential)).thenReturn(Optional.of("test@example.com"));

        assertFalse(googleDriveService.signInWithGoogle(token));
        assertTrue(token.get());
        verify(credentialManager).clearStoredCredentials();
        verify(gateway, never()).fetchAccountEmail(any());
        assertTrue(googleDriveService.signInWithGoogle());
        assertTrue(googleDriveService.isSignedIn());
        assertEquals(Optional.of("test@example.com"), googleDriveService.getSignedInAccountEmail());
    }

    @Test
    void rapidMutationsCoalesceIntoASingleBackgroundCheckpoint() throws Exception {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        GoogleDriveService coalescing = new GoogleDriveService(
                settings, credentialManager, gateway, dataSource, scheduler, 120L);
        try {
            for (int i = 0; i < 5; i++) {
                coalescing.markLocalDbDirty();
                coalescing.scheduleLocalCheckpoint("edit-" + i);
            }
            assertTrue(coalescing.isLocalDbDirty());
            verify(statement, never()).execute("CHECKPOINT SYNC");

            Thread.sleep(300L);
            verify(statement, times(1)).execute("CHECKPOINT SYNC");
        } finally {
            coalescing.shutdown();
            scheduler.shutdownNow();
            scheduler.awaitTermination(2, TimeUnit.SECONDS);
        }
    }

    @Test
    void synchronousSaveLocallyCancelsPendingDebouncedCheckpoint() throws Exception {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        GoogleDriveService coalescing = new GoogleDriveService(
                settings, credentialManager, gateway, dataSource, scheduler, 250L);
        try {
            coalescing.markLocalDbDirty();
            coalescing.scheduleLocalCheckpoint("pending-edit");

            assertTrue(coalescing.saveLocally());
            verify(statement, times(1)).execute("CHECKPOINT SYNC");

            Thread.sleep(400L);
            // The cancelled background task must not fire a second CHECKPOINT SYNC.
            verify(statement, times(1)).execute("CHECKPOINT SYNC");
        } finally {
            coalescing.shutdown();
            scheduler.shutdownNow();
            scheduler.awaitTermination(2, TimeUnit.SECONDS);
        }
    }

    private static void setPrivateField(Object target, String fieldName, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }
}
