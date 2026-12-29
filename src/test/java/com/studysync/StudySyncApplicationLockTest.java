package com.studysync;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
}
