import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.io.TempDirFactory;
import org.junit.jupiter.api.extension.AnnotatedElementContext;
import org.junit.jupiter.api.extension.ExtensionContext;

class StorageScannerTest {
    @TempDir(factory = WorkingDirectoryTempFactory.class)
    Path root;

    // Relative paths cannot cross Windows drives. JUnit still owns cleanup.
    public static class WorkingDirectoryTempFactory implements TempDirFactory {
        @Override
        public Path createTempDirectory(
                AnnotatedElementContext elementContext,
                ExtensionContext extensionContext) throws IOException {
            return Files.createTempDirectory(Path.of("").toAbsolutePath(), "scanner-test-");
        }
    }

    @BeforeEach
    @AfterEach
    void resetScanner() {
        StorageScanner.clearCache();
        StorageScanner.setProgress(null);
    }

    @Test
    void symbolicLinkRootsAreSkippedByEveryScanEntryPoint() throws IOException {
        Path target = Files.createDirectories(root.resolve("target"));
        Path nested = Files.createDirectories(target.resolve("nested"));
        Files.write(target.resolve("direct.bin"), new byte[3]);
        Files.write(nested.resolve("nested.bin"), new byte[7]);
        Path link = root.resolve("linked-root");
        createSymbolicLinkOrSkip(link, target);

        assertEquals(0, StorageScanner.calculateFolderSize(link.toFile()));
        assertTrue(StorageScanner.scanFolders(link.toFile()).isEmpty());
        assertTrue(StorageScanner.scanDirectFiles(link.toFile()).isEmpty());
        assertTrue(StorageScanner.scanAllFiles(link.toFile()).isEmpty());
        var found = new java.util.ArrayList<FileInfo>();
        StorageScanner.findFilesRecursively(link.toFile(), found);
        assertTrue(found.isEmpty());
        assertEquals(0, StorageScanner.getScannedCount());
        assertEquals(0, StorageScanner.getInaccessibleCount(), "Skipped links are not access errors");
        // Scanning the real target still works; the policy excludes the alias.
        assertEquals(10, StorageScanner.calculateFolderSize(target.toFile()));
        assertEquals(2, StorageScanner.scanAllFiles(target.toFile()).size());
    }

    @Test
    void symbolicLinkRootCannotServePreviouslyCachedDirectoryResults() throws IOException {
        Path cachedRoot = Files.createDirectory(root.resolve("cached"));
        Path oldFile = Files.write(cachedRoot.resolve("old.bin"), new byte[3]);
        Path target = Files.createDirectory(root.resolve("target"));
        Files.write(target.resolve("new.bin"), new byte[7]);
        // Probe support before changing even test-owned paths, so unsupported
        // platforms report an explicit skip rather than an unrelated failure.
        Path probe = root.resolve("probe");
        createSymbolicLinkOrSkip(probe, target);
        Files.delete(probe);
        assertEquals(3, StorageScanner.calculateFolderSize(cachedRoot.toFile()));
        assertEquals(1, StorageScanner.scanAllFiles(cachedRoot.toFile()).size());

        Files.delete(oldFile);
        Files.delete(cachedRoot);
        Files.createSymbolicLink(cachedRoot, target);

        assertEquals(0, StorageScanner.calculateFolderSize(cachedRoot.toFile()));
        assertTrue(StorageScanner.scanAllFiles(cachedRoot.toFile()).isEmpty(),
                "The root link check must run before reading the scan cache");
        assertTrue(StorageScanner.scanFolders(cachedRoot.toFile()).isEmpty());
        assertTrue(StorageScanner.scanDirectFiles(cachedRoot.toFile()).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deletedRootEvictsCachedResultsBeforeDirectoryIsRecreated(boolean filesFirst) throws IOException {
        assertUnavailableRootEvictsCaches(false, filesFirst);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rootReplacedByFileEvictsCachedResultsBeforeDirectoryIsRecreated(boolean filesFirst) throws IOException {
        assertUnavailableRootEvictsCaches(true, filesFirst);
    }

    private void assertUnavailableRootEvictsCaches(boolean replaceWithFile, boolean filesFirst) throws IOException {
        Path cachedRoot = Files.createDirectory(root.resolve("cached"));
        Path child = Files.createDirectory(cachedRoot.resolve("child"));
        Path oldFile = Files.write(child.resolve("old.bin"), new byte[3]);
        Path sibling = Files.createDirectory(root.resolve("sibling"));
        Path siblingFile = Files.write(sibling.resolve("keep.bin"), new byte[5]);
        assertEquals(8, StorageScanner.calculateFolderSize(root.toFile()));
        assertEquals(2, StorageScanner.scanAllFiles(root.toFile()).size());
        assertEquals(3, StorageScanner.calculateFolderSize(cachedRoot.toFile()));
        assertEquals(1, StorageScanner.scanAllFiles(cachedRoot.toFile()).size());
        StorageScanner.scanAllFiles(child.toFile());
        assertEquals(5, StorageScanner.calculateFolderSize(sibling.toFile()));
        StorageScanner.scanAllFiles(sibling.toFile());

        Files.delete(oldFile);
        Files.delete(child);
        Files.delete(cachedRoot);
        if (replaceWithFile) {
            Files.write(cachedRoot, new byte[11]);
        }
        // Both entry points must detect the change when queried first.
        if (filesFirst) {
            assertTrue(StorageScanner.scanAllFiles(cachedRoot.toFile()).isEmpty());
            assertEquals(0, StorageScanner.calculateFolderSize(cachedRoot.toFile()));
        } else {
            assertEquals(0, StorageScanner.calculateFolderSize(cachedRoot.toFile()));
            assertTrue(StorageScanner.scanAllFiles(cachedRoot.toFile()).isEmpty());
        }
        long scanned = StorageScanner.getScannedCount();
        assertEquals(5, StorageScanner.calculateFolderSize(sibling.toFile()));
        assertEquals(scanned, StorageScanner.getScannedCount(), "Sibling caches should survive");
        if (replaceWithFile) {
            Files.delete(cachedRoot);
        }
        Files.createDirectory(cachedRoot);
        Files.createDirectory(child);
        Path newFile = Files.write(child.resolve("new.bin"), new byte[7]);

        assertEquals(7, StorageScanner.calculateFolderSize(cachedRoot.toFile()));
        assertEquals(7, StorageScanner.calculateFolderSize(child.toFile()));
        assertEquals(List.of(newFile.toString()), StorageScanner.scanAllFiles(child.toFile())
                .stream().map(FileInfo::path).toList());
        assertEquals(List.of(newFile.toString()), StorageScanner.scanAllFiles(cachedRoot.toFile())
                .stream().map(FileInfo::path).toList());
        assertEquals(12, StorageScanner.calculateFolderSize(root.toFile()),
                "Ancestor totals must also discard the vanished directory");
        assertEquals(List.of(newFile.toString(), siblingFile.toString()).stream().sorted().toList(),
                StorageScanner.scanAllFiles(root.toFile()).stream().map(FileInfo::path).sorted().toList());
        scanned = StorageScanner.getScannedCount();
        assertEquals(5, StorageScanner.calculateFolderSize(sibling.toFile()));
        assertEquals(List.of(siblingFile.toString()), StorageScanner.scanAllFiles(sibling.toFile())
                .stream().map(FileInfo::path).toList());
        assertEquals(scanned, StorageScanner.getScannedCount(), "Sibling caches should survive");
    }

    private static void createSymbolicLinkOrSkip(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | SecurityException | IOException exception) {
            assumeTrue(false, "Symbolic links are unavailable: " + exception.getMessage());
        }
    }

    @Test
    void relativePathInvalidatesAbsoluteAncestorCaches() throws IOException {
        Path directory = Files.createDirectories(root.resolve("nested"));
        Path file = Files.write(directory.resolve("data.bin"), new byte[3]);
        assertEquals(3, StorageScanner.calculateFolderSize(root.toFile()));
        assertEquals(3, StorageScanner.scanAllFiles(root.toFile()).getFirst().sizeInBytes());

        Files.write(file, new byte[7]);
        // Resolve relative to the process directory, including any required "..".
        Path relative = Path.of("").toAbsolutePath().relativize(file.toAbsolutePath());
        StorageScanner.invalidateCache(relative.toFile());

        assertEquals(7, StorageScanner.calculateFolderSize(root.toFile()));
        assertEquals(7, StorageScanner.scanAllFiles(root.toFile()).getFirst().sizeInBytes());
    }

    @Test
    void directoryInvalidationClearsDescendantsButPreservesLookalikeSibling() throws IOException {
        Path target = Files.createDirectories(root.resolve("cache").resolve("child"));
        Path sibling = Files.createDirectories(root.resolve("cache-backup"));
        Path file = Files.write(target.resolve("data.bin"), new byte[3]);
        Files.write(sibling.resolve("keep.bin"), new byte[5]);
        assertEquals(3, StorageScanner.calculateFolderSize(target.toFile()));
        StorageScanner.scanAllFiles(target.toFile());
        assertEquals(5, StorageScanner.calculateFolderSize(sibling.toFile()));
        StorageScanner.scanAllFiles(sibling.toFile());

        Files.write(file, new byte[7]);
        StorageScanner.invalidateCache(root.resolve("cache").resolve(".").toFile());
        long scanned = StorageScanner.getScannedCount();
        assertEquals(5, StorageScanner.calculateFolderSize(sibling.toFile()));
        assertEquals(scanned, StorageScanner.getScannedCount(), "Sibling cache should survive");
        assertEquals(7, StorageScanner.calculateFolderSize(target.toFile()));
        assertEquals(7, StorageScanner.scanAllFiles(target.toFile()).getFirst().sizeInBytes());
    }

    @Test
    void alreadyDeletedFileInvalidatesAncestorCaches() throws IOException {
        Path file = Files.write(root.resolve("gone.bin"), new byte[3]);
        assertEquals(3, StorageScanner.calculateFolderSize(root.toFile()));
        assertEquals(1, StorageScanner.scanAllFiles(root.toFile()).size());

        Files.delete(file); // Only a file created inside this test's temporary directory.
        StorageScanner.invalidateCache(root.resolve(".").resolve("gone.bin").toFile());

        assertEquals(0, StorageScanner.calculateFolderSize(root.toFile()));
        assertTrue(StorageScanner.scanAllFiles(root.toFile()).isEmpty());
    }

    @Test
    void symbolicLinksDoNotCreateCyclesOrDuplicateDiskUsage() throws IOException {
        Path nested = Files.createDirectories(root.resolve("nested"));
        Path file = Files.write(nested.resolve("data.bin"), new byte[7]);
        Path ancestorLink = nested.resolve("back-to-root");
        Path fileLink = root.resolve("data-link.bin");

        try {
            Files.createSymbolicLink(ancestorLink, root);
            Files.createSymbolicLink(fileLink, file);
        } catch (UnsupportedOperationException | SecurityException | IOException exception) {
            assumeTrue(false, "Symbolic links are unavailable: " + exception.getMessage());
        }

        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            assertEquals(7, StorageScanner.calculateFolderSize(root.toFile()));
            assertEquals(
                    List.of(file.toAbsolutePath().toString()),
                    StorageScanner.scanAllFiles(root.toFile()).stream()
                            .map(FileInfo::path)
                            .toList());
        });
    }
}
