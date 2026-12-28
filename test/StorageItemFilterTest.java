import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StorageItemFilterTest {
    @TempDir
    Path temporaryDirectory;

    private String exportCsv(List<StorageItem> items) throws IOException {
        Path destination = temporaryDirectory.resolve("visible.csv");
        StorageItemCsvExporter.write(destination, items);
        return Files.readString(destination);
    }

    @Test
    void matchesAllTermsAcrossNamePathCategoryAndRecommendation() {
        StorageItem report = item(
                "C:\\Users\\Frananya\\Downloads\\Quarterly Report.PDF",
                StorageType.USER_DATA,
                CleanupAction.SAFE_TO_REVIEW,
                "User",
                "Review");
        StorageItem archive = item(
                "C:\\Temp\\archive.zip",
                StorageType.TEMPORARY_DATA,
                CleanupAction.SAFE_TO_CLEAN,
                "Temp",
                "Safe");

        assertEquals(
                List.of(report),
                StorageItemFilter.filter(
                        List.of(report, archive),
                        "DOWNLOADS user REVIEW report"));
    }

    @Test
    void supportsHumanReadableEnumNamesAsSearchTerms() {
        StorageItem system = item(
                "C:\\Windows\\memory.dmp",
                StorageType.PROTECTED_SYSTEM,
                CleanupAction.DO_NOT_DELETE,
                "System",
                "Protected");

        assertEquals(
                List.of(system),
                StorageItemFilter.filter(
                        List.of(system),
                        "protected system do not delete"));
    }

    @Test
    void blankQueryPreservesOrderWithoutAliasingMutableInput() {
        StorageItem first = item(
                "C:\\Temp\\first.log",
                StorageType.TEMPORARY_DATA,
                CleanupAction.SAFE_TO_CLEAN,
                "Temp",
                "Safe");
        StorageItem second = item(
                "C:\\Temp\\second.log",
                StorageType.TEMPORARY_DATA,
                CleanupAction.SAFE_TO_CLEAN,
                "Temp",
                "Safe");
        List<StorageItem> source = new ArrayList<>(List.of(first, second));

        List<StorageItem> filtered = StorageItemFilter.filter(source, "  ");

        assertEquals(List.of(first, second), filtered);
        assertNotSame(source, filtered);
    }

    @Test
    void returnsEmptyListWhenOneTermDoesNotMatch() {
        StorageItem archive = item(
                "C:\\Temp\\archive.zip",
                StorageType.TEMPORARY_DATA,
                CleanupAction.SAFE_TO_CLEAN,
                "Temp",
                "Safe");

        assertTrue(StorageItemFilter.filter(
                List.of(archive),
                "archive document").isEmpty());
    }

    @Test
    void combinesHumanReadableSizeConstraintsWithTextTerms() {
        StorageItem smallLog = item(
                "C:\\Temp\\small.log", 512L << 10,
                StorageType.TEMPORARY_DATA, CleanupAction.SAFE_TO_CLEAN,
                "Temp", "Safe");
        StorageItem largeArchive = item(
                "C:\\Temp\\archive.zip", 2L << 20,
                StorageType.TEMPORARY_DATA, CleanupAction.SAFE_TO_CLEAN,
                "Temp", "Safe");
        StorageItem video = item(
                "C:\\Users\\test\\Videos\\movie.mp4", 2L << 30,
                StorageType.USER_DATA, CleanupAction.SAFE_TO_REVIEW,
                "User", "Review");

        assertEquals(
                List.of(largeArchive),
                StorageItemFilter.filter(
                        List.of(smallLog, largeArchive, video),
                        "TEMP size:>=1mb size:<1GB"));
    }

    @Test
    void respectsDecimalAndInclusiveSizeBoundaries() {
        long oneAndHalfGiB = 1536L << 20;
        StorageItem image = item(
                "C:\\Users\\test\\Pictures\\disk.img", oneAndHalfGiB,
                StorageType.USER_DATA, CleanupAction.SAFE_TO_REVIEW,
                "User", "Review");

        assertEquals(List.of(image),
                StorageItemFilter.filter(List.of(image), "size:>=1.5GB"));
        assertEquals(List.of(image),
                StorageItemFilter.filter(List.of(image), "size:<=1536mb"));
        assertTrue(StorageItemFilter.filter(
                List.of(image), "size:>1.5GB").isEmpty());
        assertTrue(StorageItemFilter.filter(
                List.of(image), "size:<1536MB").isEmpty());
    }

    @Test
    void rejectsMalformedSizePredicatesWithActionableGuidance() {
        StorageItem archive = item(
                "C:\\Temp\\archive.zip", 2L << 20,
                StorageType.TEMPORARY_DATA, CleanupAction.SAFE_TO_CLEAN,
                "Temp", "Safe");

        for (String query : List.of(
                "size:=>1GB",
                "size:1GB",
                "size:>=GB",
                "size:>=-1GB",
                "size:>=1XB")) {

            IllegalArgumentException exception = assertThrows(
                    IllegalArgumentException.class,
                    () -> StorageItemFilter.filter(
                            List.of(archive), query));

            assertTrue(exception.getMessage().contains(query));
            assertTrue(exception.getMessage().contains(
                    "for example size:>=500MB"));
        }
    }

    @Test
    void keepsNonPredicateWordsContainingSizeSearchable() {
        StorageItem notes = item(
                "C:\\Users\\test\\Documents\\size-notes.txt",
                StorageType.USER_DATA, CleanupAction.SAFE_TO_REVIEW,
                "User", "Review");

        assertEquals(
                List.of(notes),
                StorageItemFilter.filter(List.of(notes), "size-notes"));
    }

    @Test
    void extensionMatchesFileNamesOnlyAndPreservesOrder() {
        StorageItem first = item("Annual.PDF", 100, false);
        StorageItem second = item("notes.pdf", 200, false);
        StorageItem backup = item("notes.pdf.bak", 300, false);
        StorageItem inPdfFolder = item("notes.txt", 400, false);
        StorageItem directory = item("archive.pdf", 500, true);
        List<StorageItem> items = List.of(first, backup, inPdfFolder, directory, second);

        assertEquals(List.of(first, second), StorageItemFilter.filter(items, "EXT:.PdF"));
        assertEquals(List.of(first, second), StorageItemFilter.filter(items, "ext:pdf"));
    }

    @Test
    void extensionCombinesWithTextAndSizeAndFlowsIntoCsvExport() throws IOException {
        StorageItem annual = item("Annual.PDF", 2L << 20, false);
        StorageItem draft = item("Annual-draft.pdf", 100, false);
        StorageItem notes = item("notes.pdf", 3L << 20, false);
        List<StorageItem> visible = StorageItemFilter.filter(
                List.of(annual, draft, notes), "annual ext:pdf size:>=1MB");

        assertEquals(List.of(annual), visible);
        String csv = exportCsv(visible);
        assertTrue(csv.contains("\"Annual.PDF\""));
        assertFalse(csv.contains("Annual-draft.pdf"));
        assertFalse(csv.contains("notes.pdf"));
    }

    @Test
    void supportsCompoundSuffixesAndRequiresAllExtensionPredicates() {
        StorageItem archive = item("backup.TAR.GZ", 100, false);
        StorageItem gzip = item("backup.gz", 100, false);
        List<StorageItem> items = List.of(archive, gzip);

        assertEquals(List.of(archive), StorageItemFilter.filter(items, "ext:tar.gz ext:gz"));
        assertEquals(items, StorageItemFilter.filter(items, "ext:gz"));
        assertTrue(StorageItemFilter.filter(items, "ext:gz ext:zip").isEmpty());
    }

    @Test
    void rejectsMalformedExtensionPredicatesEvenWithNoRows() {
        for (String query : List.of("ext:", "ext:.", "ext:*.pdf", "ext:../pdf",
                "ext:pdf.", "ext:tar..gz", "ext:pdf,txt")) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> StorageItemFilter.filter(List.of(), query));
            assertTrue(error.getMessage().contains(query));
            assertTrue(error.getMessage().contains("Use ext:pdf"));
        }
    }

    @Test
    void phrasesRequireContiguousTextAndCombineWithPredicatesForExport() throws IOException {
        StorageItem report = item("Annual Report.PDF", 2L << 20, false);
        StorageItem draft = item("Annual Draft Report.PDF", 2L << 20, false);
        StorageItem small = item("Annual Report small.pdf", 100, false);
        StorageItem text = item("Annual Report.txt", 2L << 20, false);
        List<StorageItem> source = List.of(draft, report, small, text);

        List<StorageItem> visible = StorageItemFilter.filter(source,
                "\"ANNUAL report\" user ext:pdf size:>=1MB");

        assertEquals(List.of(report), visible);
        String csv = exportCsv(visible);
        assertTrue(csv.contains("\"Annual Report.PDF\""));
        assertFalse(csv.contains("Draft"));
        assertFalse(csv.contains("small.pdf"));
        assertFalse(csv.contains("Report.txt"));
        assertEquals(List.of(draft, report, small, text), source);
    }

    @Test
    void phrasesPreserveWindowsBackslashesAndInternalSpaces() {
        StorageItem report = item("C:\\Users\\Francis\\Annual Reports\\final.pdf",
                StorageType.USER_DATA, CleanupAction.SAFE_TO_REVIEW, "User", "Review");
        assertEquals(List.of(report), StorageItemFilter.filter(List.of(report),
                "\"C:\\Users\\Francis\\Annual Reports\" ext:pdf"));
        assertTrue(StorageItemFilter.filter(List.of(report),
                "\"Annual  Reports\"").isEmpty());
    }

    @Test
    void multiplePhrasesCanMatchDifferentFieldsButCannotSpanFieldBoundaries() {
        StorageItem item = item("report.pdf", StorageType.USER_DATA,
                CleanupAction.SAFE_TO_REVIEW, "User files", "Review manually");
        assertEquals(List.of(item), StorageItemFilter.filter(List.of(item),
                "\"user files\"\t\"review manually\""));
        assertTrue(StorageItemFilter.filter(List.of(item),
                "\"files review\"").isEmpty());
    }

    @Test
    void quotedPredicateSyntaxIsLiteralText() {
        StorageItem note = item("size:>=1GB ext:*.pdf", 1, false);
        assertEquals(List.of(note), StorageItemFilter.filter(List.of(note),
                "\"size:>=1GB\" \"ext:*.pdf\""));
        assertTrue(StorageItemFilter.filter(List.of(note), "size:>=1GB").isEmpty());
    }

    @Test
    void malformedPhrasesAreRejectedEvenWithoutRows() {
        for (String query : List.of("\"annual report", "\"\"", "\"  \"",
                "annual\"report", "\"annual\"report", "\"annual\"\"report\"")) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> StorageItemFilter.filter(List.of(), query));
            assertTrue(error.getMessage().contains("Invalid quoted phrase"));
            assertTrue(error.getMessage().contains("\"annual report\" ext:pdf"));
        }
    }

    @Test
    void kindUsesDirectoryMetadataAndPreservesRowOrder() {
        StorageItem directory = item("archive.pdf", 100, true);
        StorageItem file = item("directory-notes.txt", 100, false);
        StorageItem secondDirectory = item("files", 100, true);
        StorageItem secondFile = item("folder.pdf", 100, false);
        List<StorageItem> source = List.of(directory, file, secondDirectory, secondFile);
        assertEquals(List.of(file, secondFile), StorageItemFilter.filter(source, "KIND:FiLe"));
        assertEquals(List.of(directory, secondDirectory),
                StorageItemFilter.filter(source, "kind:DIRECTORY"));
        assertEquals(List.of(directory, file, secondDirectory, secondFile), source);
    }

    @Test
    void kindCombinesWithPhrasesSizeAndExtensionBeforeCsvExport() throws IOException {
        StorageItem directory = item("Annual Report folder.pdf", 3L << 20, true);
        StorageItem report = item("Annual Report.PDF", 2L << 20, false);
        StorageItem small = item("Annual Report small.pdf", 100, false);
        StorageItem text = item("Annual Report.txt", 2L << 20, false);
        List<StorageItem> visible = StorageItemFilter.filter(
                List.of(directory, report, small, text),
                "kind:file \"annual report\" ext:pdf size:>=1MB");
        assertEquals(List.of(report), visible);
        String csv = exportCsv(visible);
        assertTrue(csv.contains("\"Annual Report.PDF\""));
        assertFalse(csv.contains("folder.pdf"));
        assertFalse(csv.contains("small.pdf"));
        assertFalse(csv.contains("Report.txt"));
        assertEquals(List.of(directory), StorageItemFilter.filter(
                List.of(directory, report), "kind:directory \"annual report\" size:>=1MB"));
    }

    @Test
    void quotedKindsAreLiteralAndRepeatedPredicatesUseAndSemantics() {
        StorageItem literal = item("kind:directory", 100, false);
        StorageItem directory = item("archive", 100, true);
        List<StorageItem> source = List.of(literal, directory);
        assertEquals(List.of(literal), StorageItemFilter.filter(source, "\"kind:directory\""));
        assertEquals(List.of(literal), StorageItemFilter.filter(source, "kind:file kind:file"));
        assertTrue(StorageItemFilter.filter(source, "kind:file kind:directory").isEmpty());
        assertTrue(StorageItemFilter.filter(source, "kind:directory ext:pdf").isEmpty());
    }

    @Test
    void malformedKindsGiveGuidanceEvenWithoutRows() {
        for (String query : List.of("kind:", "kind:folder", "kind:files",
                "kind:*", "kind:file,directory")) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> StorageItemFilter.filter(List.of(), query));
            assertTrue(error.getMessage().contains(query));
            assertTrue(error.getMessage().contains("Use kind:file or kind:directory"));
        }
    }

    @Test
    void quotedPhraseRetainsLeadingAndTrailingSpaces() throws IOException {
        StorageItem surrounded = item("the annual report.pdf", 2048, false);
        StorageItem prefix = item("annual report.pdf", 2048, false);
        StorageItem suffix = item("the annual.pdf", 2048, false);
        List<StorageItem> rows = List.of(prefix, surrounded, suffix);
        assertEquals(List.of(surrounded), StorageItemFilter.filter(rows,
                "\" annual \" ext:pdf size:>=1KB"));
        String csv = exportCsv(StorageItemFilter.filter(rows, "\" annual \""));
        assertTrue(csv.contains("the annual report.pdf"));
        assertFalse(csv.contains("\"annual report.pdf\""));
        assertFalse(csv.contains("the annual.pdf"));
    }

    @Test
    void phraseWhitespaceAtFieldEdgesRemainsSearchable() {
        StorageItem padded = item("padded.txt", StorageType.USER_DATA,
                CleanupAction.SAFE_TO_REVIEW, "  Special  ", "Review");
        StorageItem plain = item("plain.txt", StorageType.USER_DATA,
                CleanupAction.SAFE_TO_REVIEW, "Special", "Review");
        assertEquals(List.of(padded), StorageItemFilter.filter(
                List.of(plain, padded), "\"  SPECIAL  \""));
        assertEquals(List.of(plain, padded), StorageItemFilter.filter(
                List.of(plain, padded), "special"));
    }

    private static StorageItem item(
            String name, long size, boolean directory) {
        return new StorageItem(new File("reports.pdf", name), name, size, directory,
                StorageType.USER_DATA, CleanupAction.SAFE_TO_REVIEW,
                "User", "Review", "test-badge", true, false);
    }

    private static StorageItem item(
            String path,
            StorageType storageType,
            CleanupAction cleanupAction,
            String typeLabel,
            String recommendation) {

        return item(path, 100, storageType, cleanupAction,
                typeLabel, recommendation);
    }

    private static StorageItem item(
            String path,
            long size,
            StorageType storageType,
            CleanupAction cleanupAction,
            String typeLabel,
            String recommendation) {

        File file = new File(path);
        return new StorageItem(
                file,
                file.getName(),
                size,
                false,
                storageType,
                cleanupAction,
                typeLabel,
                recommendation,
                "test-badge",
                true,
                false);
    }
}
