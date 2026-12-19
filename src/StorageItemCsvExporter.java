import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Objects;

/** Exports the currently visible storage rows for review outside DiskScope. */
final class StorageItemCsvExporter {
    private static final String HEADER =
            "\"Name\",\"Path\",\"SizeBytes\",\"Kind\",\"StorageType\","
                    + "\"CleanupAction\",\"Recommendation\"\r\n";

    private StorageItemCsvExporter() {
    }

    static void write(Path destination, List<StorageItem> items) throws IOException {
        Path target = Objects.requireNonNull(destination, "destination").toAbsolutePath();
        Objects.requireNonNull(items, "items");
        if (Files.isDirectory(target)) {
            throw new IOException("CSV destination is a directory: " + target);
        }
        Path pending = Files.createTempFile(target.getParent(), ".diskscope-", ".csv.tmp");
        try {
            try (Writer csv = Files.newBufferedWriter(pending, StandardCharsets.UTF_8)) {
                writeRows(csv, items);
            }
            try {
                Files.move(pending, target,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(pending, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    private static void writeRows(Writer csv, List<StorageItem> items) throws IOException {
        // A UTF-8 BOM lets current Windows spreadsheet applications recognize
        // non-ASCII filenames without requiring an import wizard.
        csv.append('\uFEFF').append(HEADER);

        for (StorageItem item : items) {
            Objects.requireNonNull(item, "items must not contain null");
            appendText(csv, item.name());
            csv.append(',');
            appendText(csv, item.file().getAbsolutePath());
            csv.append(',').append(Long.toString(item.sizeInBytes())).append(',');
            appendText(csv, item.directory() ? "Directory" : "File");
            csv.append(',');
            appendText(csv, item.storageType().name());
            csv.append(',');
            appendText(csv, item.cleanupAction().name());
            csv.append(',');
            appendText(csv, item.recommendationLabel());
            csv.append("\r\n");
        }
    }

    private static void appendText(Writer csv, String value) throws IOException {
        String safe = neutralizeFormula(Objects.requireNonNull(value, "CSV field"));
        csv.append('"')
                .append(safe.replace("\"", "\"\""))
                .append('"');
    }

    private static String neutralizeFormula(String value) {
        int firstContent = 0;
        while (firstContent < value.length()
                && Character.isWhitespace(value.charAt(firstContent))) {
            firstContent++;
        }

        if (firstContent < value.length()
                && "=+-@".indexOf(value.charAt(firstContent)) >= 0) {
            return "'" + value;
        }

        return value;
    }
}
