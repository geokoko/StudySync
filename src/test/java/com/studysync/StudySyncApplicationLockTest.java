package com.studysync;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudySyncApplicationLockTest {

    @Test
    void distinctDatabasePathsLockConcurrentlyWhileSameCanonicalPathBlocks(@TempDir Path tempDir) throws Exception {
        Path locksDir = tempDir.resolve("locks");
        Path installedDb = tempDir.resolve("installed/data/studysync.mv.db");
        Path devDb = tempDir.resolve("workspace/data/studysync.mv.db");
        Path nonNormalizedDevDb = tempDir.resolve("workspace/subdir/../data/studysync.mv.db");

        assertEquals(
                StudySyncApplication.lockFileForDatabase(locksDir, devDb),
                StudySyncApplication.lockFileForDatabase(locksDir, nonNormalizedDevDb));
        assertNotEquals(
                StudySyncApplication.lockFileForDatabase(locksDir, installedDb),
                StudySyncApplication.lockFileForDatabase(locksDir, devDb));

        Optional<StudySyncApplication.InstanceLock> firstInstalled =
                StudySyncApplication.tryAcquireInstanceLock(locksDir, installedDb);
        Optional<StudySyncApplication.InstanceLock> firstDev =
                StudySyncApplication.tryAcquireInstanceLock(locksDir, devDb);

        try (var installedLock = firstInstalled.orElseThrow();
             var devLock = firstDev.orElseThrow()) {
            assertTrue(StudySyncApplication.tryAcquireInstanceLock(locksDir, nonNormalizedDevDb).isEmpty(),
                    "second acquire on the same canonical database path must be refused");
            assertNotEquals(installedLock.lockFile(), devLock.lockFile());
        }

        try (var reacquired = StudySyncApplication.tryAcquireInstanceLock(locksDir, devDb).orElseThrow()) {
            assertEquals(StudySyncApplication.lockFileForDatabase(locksDir, devDb), reacquired.lockFile());
        }
    }

    @Test
    void symlinkedDatabasePathSharesCanonicalLockAndBlocksConcurrentAcquire(@TempDir Path tempDir) throws Exception {
        Path locksDir = tempDir.resolve("locks");
        Path realDataDir = Files.createDirectories(tempDir.resolve("real/data"));
        Path symlinkDataDir = Files.createSymbolicLink(tempDir.resolve("linked-data"), realDataDir);

        Path realDb = realDataDir.resolve("studysync.mv.db");
        Path linkedDb = symlinkDataDir.resolve("studysync.mv.db");

        assertEquals(
                StudySyncApplication.lockFileForDatabase(locksDir, realDb),
                StudySyncApplication.lockFileForDatabase(locksDir, linkedDb),
                "Symlinked database paths must hash to the same canonical lock file even before DB creation");

        try (var realLock = StudySyncApplication.tryAcquireInstanceLock(locksDir, realDb).orElseThrow()) {
            assertTrue(StudySyncApplication.tryAcquireInstanceLock(locksDir, linkedDb).isEmpty(),
                    "Second instance opening the same DB through a symlink must be blocked");
            assertEquals(StudySyncApplication.lockFileForDatabase(locksDir, linkedDb), realLock.lockFile());
        }
    }
}
