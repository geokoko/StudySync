package com.studysync;

import com.studysync.application.StudySyncJavaFXApp;
import com.studysync.bootstrap.PendingDownloadApplier;
import com.studysync.integration.drive.GoogleDriveBootstrap;
import com.studysync.integration.drive.GoogleDriveSettings;
import com.studysync.integration.drive.GoogleDriveSettingsLoader;
import javafx.application.Application;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Main entry point for the StudySync desktop application.
 * 
 * <p>This class serves as the bridge between Spring Boot's dependency injection
 * framework and JavaFX's application lifecycle. It initializes the Spring context
 * first, then launches the JavaFX application with access to Spring-managed beans.</p>
 * 
 * <p>The application follows a clean architecture pattern with distinct layers:
 * <ul>
 *   <li><strong>Domain:</strong> Business logic and entities</li>
 *   <li><strong>Infrastructure:</strong> Data persistence and external services</li>
 *   <li><strong>Presentation:</strong> JavaFX UI components and controllers</li>
 *   <li><strong>Configuration:</strong> Spring configuration and properties</li>
 * </ul></p>
 * 
 * @author geokoko
 * @version 0.1.2
 * @since 0.1.0
 */
@SpringBootApplication
public class StudySyncApplication {

    public static final int RESTART_EXIT_CODE = 75;
    
    /** The Spring application context instance shared across the application. */
    private static ConfigurableApplicationContext springContext;
    private static volatile int requestedExitCode = 0;

    /** Held for the lifetime of the process to enforce one instance per local database path. */
    private static InstanceLock activeInstanceLock;

    /**
     * Main method that starts the StudySync application.
     *
     * @param args command line arguments passed to both Spring Boot and JavaFX
     */
    public static void main(final String[] args) {
        GoogleDriveSettings driveSettings = GoogleDriveSettingsLoader.load();

        // Enforce single instance per canonical database path so dev runs on a separate DB
        // do not collide with an installed desktop instance.
        if (!acquireInstanceLock(driveSettings.localDatabasePath())) {
            System.err.println("StudySync is already running for this database. Exiting.");
            System.exit(1);
        }

        // Disable Spring Boot's automatic shutdown when main method ends
        System.setProperty("java.awt.headless", "false");

        PendingDownloadApplier.applyIfPresent(driveSettings.localDatabasePath());

        // Attempt to initialize Google Drive hosted data (if configured) before Spring initializes the database
        GoogleDriveBootstrap.initialize(driveSettings);

        // Configure Spring Boot for faster startup
        SpringApplication app = new SpringApplication(StudySyncApplication.class);

        // Enable lazy initialization for faster startup
        app.setLazyInitialization(true);

        // Reduce startup output
        app.setLogStartupInfo(false);
        app.setBannerMode(org.springframework.boot.Banner.Mode.OFF);

        // Start Spring Boot application context
        springContext = app.run(args);

        // Launch JavaFX application
        Application.launch(StudySyncJavaFXApp.class, args);
        shutdown();
        if (requestedExitCode != 0) {
            System.exit(requestedExitCode);
        }
    }

    public static void requestRestart() {
        requestedExitCode = RESTART_EXIT_CODE;
    }

    /**
     * Attempts to acquire an exclusive file lock keyed by the canonicalized database path.
     * The lock file is held for the lifetime of the JVM process and released in {@link #shutdown()}.
     *
     * @return true if the lock was acquired (no other instance running for that database)
     */
    private static boolean acquireInstanceLock(Path databasePath) {
        Path locksDir = Path.of(System.getProperty("user.home"), ".local", "share", "studysync", "locks");
        try {
            Optional<InstanceLock> lock = tryAcquireInstanceLock(locksDir, databasePath);
            if (lock.isEmpty()) {
                return false;
            }
            activeInstanceLock = lock.get();
            return true;
        } catch (IOException e) {
            System.err.println("Warning: could not check instance lock: " + e.getMessage());
            return true; // allow startup if the filesystem does not support locking
        }
    }

    /**
     * Package-visible seam for per-database instance locking. Returns empty when another
     * instance (or lock handle in this JVM) already holds the lock for {@code databasePath}.
     */
    static Optional<InstanceLock> tryAcquireInstanceLock(Path locksDir, Path databasePath) throws IOException {
        Path lockFile = lockFileForDatabase(locksDir, databasePath);
        Files.createDirectories(lockFile.getParent());
        RandomAccessFile raf = new RandomAccessFile(lockFile.toFile(), "rw");
        try {
            FileChannel channel = raf.getChannel();
            FileLock lock = channel.tryLock();
            if (lock == null) {
                raf.close();
                return Optional.empty();
            }
            return Optional.of(new InstanceLock(raf, lock, lockFile));
        } catch (OverlappingFileLockException e) {
            try {
                raf.close();
            } catch (IOException ignored) {
                // ignore close errors on already-locked handle
            }
            return Optional.empty();
        } catch (IOException e) {
            try {
                raf.close();
            } catch (IOException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
    }

    static Path lockFileForDatabase(Path locksDir, Path databasePath) {
        Path raw = (databasePath != null ? databasePath : Path.of("data", "studysync.mv.db"))
                .toAbsolutePath().normalize();
        Path resolved = canonicalizePath(raw);
        String hash = sha256Hex(resolved.toString());
        return locksDir.resolve(hash + ".lock");
    }

    /**
     * Resolves filesystem symlinks via {@link Path#toRealPath} even when the database file
     * itself does not exist yet (resolving the nearest existing ancestor and re-appending
     * remaining path segments).
     */
    private static Path canonicalizePath(Path path) {
        try {
            if (Files.exists(path)) {
                return path.toRealPath();
            }
            Path existing = path.getParent();
            java.util.Deque<Path> trailing = new java.util.ArrayDeque<>();
            trailing.addFirst(path.getFileName());
            while (existing != null && !Files.exists(existing)) {
                trailing.addFirst(existing.getFileName());
                existing = existing.getParent();
            }
            if (existing == null) {
                return path;
            }
            Path real = existing.toRealPath();
            for (Path part : trailing) {
                real = real.resolve(part);
            }
            return real;
        } catch (IOException e) {
            return path;
        }
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    static final class InstanceLock implements AutoCloseable {
        private final RandomAccessFile raf;
        private final FileLock lock;
        private final Path lockFile;

        InstanceLock(RandomAccessFile raf, FileLock lock, Path lockFile) {
            this.raf = raf;
            this.lock = lock;
            this.lockFile = lockFile;
        }

        Path lockFile() {
            return lockFile;
        }

        @Override
        public void close() throws IOException {
            try {
                if (lock != null && lock.isValid()) {
                    lock.release();
                }
            } finally {
                if (raf != null) {
                    raf.close();
                }
            }
        }
    }
    
    /**
     * Provides access to the Spring application context for JavaFX components.
     * 
     * <p>This method allows JavaFX components to access Spring-managed beans
     * and services. It should be called only after the Spring context has been
     * initialized in the main method.</p>
     * 
     * @return the configured Spring application context
     * @throws IllegalStateException if called before Spring context initialization
     */
    public static ConfigurableApplicationContext getSpringContext() {
        if (springContext == null) {
            throw new IllegalStateException("Spring context not initialized");
        }
        return springContext;
    }
    
    /**
     * Gracefully shuts down the Spring application context.
     * 
     * <p>This method should be called when the JavaFX application is closing
     * to ensure proper cleanup of Spring-managed resources, database connections,
     * and other services.</p>
     * 
     * <p>The method is idempotent and safe to call multiple times.</p>
     */
    public static void shutdown() {
        if (springContext != null && springContext.isActive()) {
            springContext.close();
            springContext = null;
        }
        if (activeInstanceLock != null) {
            try {
                activeInstanceLock.close();
            } catch (IOException ignored) {
                // best-effort release on shutdown
            } finally {
                activeInstanceLock = null;
            }
        }
    }
}
