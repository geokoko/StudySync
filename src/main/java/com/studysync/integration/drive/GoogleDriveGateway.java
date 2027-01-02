package com.studysync.integration.drive;

import com.google.api.client.auth.oauth2.Credential;
import com.google.api.client.http.FileContent;
import com.google.api.client.http.HttpRequestInitializer;
import com.google.api.services.drive.Drive;
import com.google.api.services.drive.model.File;
import com.google.api.services.drive.model.FileList;
import com.google.api.services.oauth2.Oauth2;
import com.google.api.services.oauth2.model.Userinfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Low level helper that communicates with Google Drive/OAuth APIs.
 */
public class GoogleDriveGateway {

    private static final Logger logger = LoggerFactory.getLogger(GoogleDriveGateway.class);

    private static final int HTTP_CONNECT_TIMEOUT_MS = 30_000;
    private static final int HTTP_READ_TIMEOUT_MS = 60_000;

    private final GoogleDriveSettings settings;
    private final GoogleCredentialManager credentialManager;

    public GoogleDriveGateway(GoogleDriveSettings settings, GoogleCredentialManager credentialManager) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.credentialManager = Objects.requireNonNull(credentialManager, "credentialManager");
    }

    public Optional<String> fetchAccountEmail(Credential credential) {
        try {
            Oauth2 oauth2 = new Oauth2.Builder(credentialManager.httpTransport(), credentialManager.jsonFactory(),
                    timeoutInitializer(credential))
                    .setApplicationName(settings.applicationName())
                    .build();
            Userinfo info = oauth2.userinfo().get().execute();
            return Optional.ofNullable(info.getEmail());
        } catch (IOException e) {
            logger.warn("Unable to fetch Google account info: {}", e.getMessage());
            return Optional.empty();
        }
    }

    public boolean downloadDatabaseFromDrive(Credential credential) {
        return downloadDatabaseToPath(credential, settings.localDatabasePath()).isPresent();
    }

    public Optional<RemoteDatabaseSnapshot> downloadDatabaseToPath(Credential credential, Path destinationPath) {
        if (credential == null) {
            return Optional.empty();
        }
        try {
            Drive drive = buildDriveClient(credential);
            Optional<String> folderId = ensureAppFolder(drive);
            if (folderId.isEmpty()) {
                logger.info("Google Drive folder '{}' not found and could not be created", settings.folderName());
                return Optional.empty();
            }
            Optional<File> databaseFile = findDatabaseFile(drive, folderId.get());
            if (databaseFile.isEmpty()) {
                logger.info("No existing StudySync database found in Google Drive. A new one will be created on upload.");
                return Optional.empty();
            }

            Path absDestinationPath = destinationPath.toAbsolutePath();
            Path targetDirectory = absDestinationPath.getParent() != null
                    ? absDestinationPath.getParent()
                    : Path.of(".").toAbsolutePath();
            Files.createDirectories(targetDirectory);
            Path tempFile = Files.createTempFile(targetDirectory, "studysync-drive-", ".tmp");
            try {
                try (OutputStream outputStream = Files.newOutputStream(tempFile)) {
                    drive.files().get(databaseFile.get().getId()).executeMediaAndDownloadTo(outputStream);
                }
                PendingDownloadSupport.moveReplacing(tempFile, absDestinationPath);
            } catch (IOException e) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException suppressed) {
                    e.addSuppressed(suppressed);
                }
                throw e;
            }

            RemoteDatabaseSnapshot snapshot = new RemoteDatabaseSnapshot(
                    databaseFile.get().getId(),
                    databaseFile.get().getSize() != null ? databaseFile.get().getSize() : Files.size(absDestinationPath),
                    databaseFile.get().getModifiedTime() != null
                            ? databaseFile.get().getModifiedTime().getValue()
                            : Files.getLastModifiedTime(absDestinationPath).toInstant().toEpochMilli());
            logger.info("Downloaded StudySync database from Google Drive to {}", absDestinationPath);
            return Optional.of(snapshot);
        } catch (IOException e) {
            logger.warn("Failed to download StudySync database from Google Drive: {}", e.getMessage());
            return Optional.empty();
        }
    }

    public boolean uploadDatabaseToDrive(Credential credential) {
        return uploadDatabaseToDrive(credential, settings.localDatabasePath());
    }

    /**
     * Uploads an immutable database snapshot file to Google Drive so concurrent H2 writes
     * or debounced checkpoints on the live {@code .mv.db} cannot tear the uploaded bytes.
     */
    public boolean uploadDatabaseToDrive(Credential credential, Path snapshotPath) {
        if (credential == null || snapshotPath == null) {
            return false;
        }
        if (!Files.exists(snapshotPath)) {
            logger.info("Local StudySync database snapshot not found at {}. Nothing to upload.", snapshotPath);
            return false;
        }
        try {
            long fileSize = Files.size(snapshotPath);
            logger.info("Uploading database snapshot: {} ({} bytes, lastModified={})",
                    snapshotPath.toAbsolutePath(), fileSize, Files.getLastModifiedTime(snapshotPath));
        } catch (IOException ignored) {
            // Non-fatal — just diagnostic logging
        }
        try {
            Drive drive = buildDriveClient(credential);
            Optional<String> folderId = ensureAppFolder(drive);
            if (folderId.isEmpty()) {
                return false;
            }

            Optional<File> existingFile = findDatabaseFile(drive, folderId.get());
            FileContent mediaContent = new FileContent("application/octet-stream", snapshotPath.toFile());
            if (existingFile.isPresent()) {
                drive.files().update(existingFile.get().getId(), null, mediaContent)
                        .setFields("id")
                        .execute();
                logger.info("Updated StudySync database on Google Drive (file id={})", existingFile.get().getId());
            } else {
                File metadata = new File();
                metadata.setName(settings.remoteFileName());
                metadata.setParents(Collections.singletonList(folderId.get()));
                drive.files().create(metadata, mediaContent)
                        .setFields("id")
                        .execute();
                logger.info("Uploaded StudySync database to Google Drive folder '{}'", settings.folderName());
            }
            return true;
        } catch (IOException e) {
            logger.warn("Failed to upload StudySync database to Google Drive: {}", e.getMessage());
            return false;
        }
    }

    private Drive buildDriveClient(Credential credential) {
        return new Drive.Builder(credentialManager.httpTransport(), credentialManager.jsonFactory(),
                timeoutInitializer(credential))
                .setApplicationName(settings.applicationName())
                .build();
    }

    /**
     * Wraps the credential with explicit timeouts so a dead connection fails
     * with an IOException instead of hanging Drive calls (and the UI awaiting
     * them) forever.
     */
    private HttpRequestInitializer timeoutInitializer(Credential credential) {
        return request -> {
            credential.initialize(request);
            request.setConnectTimeout(HTTP_CONNECT_TIMEOUT_MS);
            request.setReadTimeout(HTTP_READ_TIMEOUT_MS);
        };
    }

    private Optional<String> ensureAppFolder(Drive drive) throws IOException {
        FileList folderList = drive.files().list()
                .setQ(String.format("mimeType='application/vnd.google-apps.folder' and name='%s' and trashed=false", settings.folderName()))
                .setFields("files(id, name)")
                .setPageSize(1)
                .execute();
        if (folderList.getFiles() != null && !folderList.getFiles().isEmpty()) {
            return Optional.of(folderList.getFiles().get(0).getId());
        }

        File fileMetadata = new File();
        fileMetadata.setName(settings.folderName());
        fileMetadata.setMimeType("application/vnd.google-apps.folder");
        fileMetadata.setParents(List.of("root"));
        File createdFolder = drive.files().create(fileMetadata)
                .setFields("id")
                .execute();
        return Optional.ofNullable(createdFolder.getId());
    }

    private Optional<File> findDatabaseFile(Drive drive, String folderId) throws IOException {
        String query = String.format("name='%s' and '%s' in parents and trashed=false", settings.remoteFileName(), folderId);
        FileList fileList = drive.files().list()
                .setQ(query)
                .setFields("files(id, name, modifiedTime, size)")
                .setPageSize(1)
                .execute();
        if (fileList.getFiles() == null || fileList.getFiles().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(fileList.getFiles().get(0));
    }

    /**
     * Fetches the last-modified time of the remote database file on Google Drive.
     *
     * <p>Returns {@link Optional#empty()} only when the remote folder or database file
     * genuinely does not exist; network/API failures propagate as {@link IOException} so
     * callers never mistake an outage for a missing remote database.</p>
     *
     * @param credential the OAuth credential
     * @return the remote file's modification time, or empty if no remote database exists
     * @throws IOException if Google Drive metadata cannot be queried
     */
    public Optional<Instant> getRemoteModifiedTime(Credential credential) throws IOException {
        if (credential == null) {
            return Optional.empty();
        }
        Drive drive = buildDriveClient(credential);
        Optional<String> folderId = ensureAppFolder(drive);
        if (folderId.isEmpty()) {
            throw new IOException("Google Drive did not return the application folder ID");
        }
        Optional<File> file = findDatabaseFile(drive, folderId.get());
        if (file.isEmpty()) {
            return Optional.empty();
        }
        if (file.get().getModifiedTime() == null) {
            throw new IOException("Google Drive did not return the database modification time");
        }
        return Optional.of(Instant.ofEpochMilli(file.get().getModifiedTime().getValue()));
    }
}
