import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StorageItemCsvExporterTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void exportsUtf8RowsWithCsvEscapingAndFormulaNeutralization() throws IOException {
        StorageItem item = new StorageItem(
                new File("reports", "quarter,one.txt"),
                "=HYPERLINK(\"https://example.test\")",
                42,
                false,
                StorageType.USER_DATA,
                CleanupAction.SAFE_TO_REVIEW,
                "User",
                "Review \"manually\", then clean\nif appropriate",
                "review-badge",
                true,
                true);

        Path destination = temporaryDirectory.resolve("escaped.csv");
        StorageItemCsvExporter.write(destination, List.of(item));
        String csv = Files.readString(destination, StandardCharsets.UTF_8);

        assertTrue(csv.startsWith(
                "\uFEFF\"Name\",\"Path\",\"SizeBytes\",\"Kind\","
                        + "\"StorageType\",\"CleanupAction\",\"Recommendation\"\r\n"));
        assertTrue(csv.contains(
                "\"'=HYPERLINK(\"\"https://example.test\"\")\""));
        assertTrue(csv.contains("\"42\"") == false);
        assertTrue(csv.contains(",42,\"File\",\"USER_DATA\",\"SAFE_TO_REVIEW\","));
        assertTrue(csv.contains(
                "\"Review \"\"manually\"\", then clean\nif appropriate\""));
        assertTrue(csv.endsWith("\r\n"));
    }

    @Test
    void replacesExistingExportWithExactUtf8Document() throws Exception {
        StorageItem item = new StorageItem(
                new File("Résumé.txt"),
                "Résumé.txt",
                7,
                false,
                StorageType.USER_DATA,
                CleanupAction.SAFE_TO_REVIEW,
                "User",
                "Review",
                "review-badge",
                true,
                true);
        Path destination = temporaryDirectory.resolve("visible-results.csv");
        Files.writeString(destination, "previous export");
        String expected = "\uFEFF\"Name\",\"Path\",\"SizeBytes\",\"Kind\",\"StorageType\","
                + "\"CleanupAction\",\"Recommendation\"\r\n"
                + "\"Résumé.txt\",\"" + item.file().getAbsolutePath().replace("\"", "\"\"")
                + "\",7,\"File\",\"USER_DATA\",\"SAFE_TO_REVIEW\",\"Review\"\r\n";

        StorageItemCsvExporter.write(destination, List.of(item));

        assertEquals(expected, Files.readString(destination, StandardCharsets.UTF_8));
    }

    @Test
    void preservesExistingExportIfEncodingFails() throws IOException {
        Path destination = temporaryDirectory.resolve("existing.csv");
        Files.writeString(destination, "previous export");
        StorageItem valid = StorageItem.fromFile(new FileInfo("valid.txt", 7));
        StorageItem invalid = new StorageItem(new File("invalid.txt"), "invalid\uD800", 7, false,
                StorageType.USER_DATA, CleanupAction.SAFE_TO_REVIEW,
                "User", "Review", "review-badge", true, true);

        assertThrows(IOException.class,
                () -> StorageItemCsvExporter.write(destination, List.of(valid, invalid)));
        assertEquals("previous export", Files.readString(destination));
        try (var files = Files.list(temporaryDirectory)) {
            assertEquals(List.of(destination), files.toList());
        }
    }
}
