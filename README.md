[README.md](https://github.com/user-attachments/files/31042010/README.md)
# DiskScope

A fast Windows storage analyzer built with **Java 21, JavaFX, JNA, and NTFS metadata scanning**.

DiskScope scans a Windows drive, shows where storage is being used, identifies large files and cleanup candidates, protects critical system files, and safely moves deletions to the Windows Recycle Bin.

The project started as a normal recursive Java filesystem scanner, but was redesigned around the **NTFS Master File Table (MFT)** after performance became a major bottleneck.

![DiskScope](screenshots/Screenshot%202026-08-13%20205247.png)

---

## Why I Built It

The first version of DiskScope used normal recursive Java filesystem traversal. It worked, but scanning a drive containing hundreds of thousands of directories took roughly **12 minutes**.

Instead of trying to micro-optimize recursive traversal, I redesigned the scanner around NTFS metadata.

The final architecture reads the NTFS **Master File Table**, reconstructs paths from file and parent references, extracts logical file sizes directly from NTFS records, and builds an in-memory index for fast browsing.

Representative development performance:

```text
Recursive Java scanner
        ↓
~12 minutes

NTFS / MFT scanner
        ↓
~9–10 seconds initial indexing

After indexing
        ↓
RAM-backed folder browsing
        ↓
Near-instant
```

That is roughly a **75x improvement** for the initial full-drive scan on the development machine.

> Performance varies depending on hardware, drive contents, MFT size, and system load.

---

## Features

- Fast NTFS/MFT drive scanning
- Java fallback scanner when raw NTFS access is unavailable
- Cycle-safe fallback traversal that skips symbolic-link entries and scan roots,
  including roots replaced by a link after caching
- Fallback cache eviction when a scanned directory disappears or becomes a file or link,
  so recreated directories receive fresh sizes and file lists
- RAM-backed folder browsing after indexing
- Cycle-safe NTFS file queries that expand each directory ID once, including self-referencing roots
- Folder-size aggregation through every indexed ancestor, including trees deeper than
  256 directories, with cycle detection for corrupt parent links
- Largest-files view
- Deterministic largest-file selection: size descending, then full path ascending
  using Java's case-sensitive string order, including ties at the result limit
- Largest-files selection applies cleanup eligibility before the 20-file limit,
  so protected or otherwise ineligible files do not crowd out reviewable files
- Live multi-term filtering by name, path, category, recommendation, file extension, and
  human-readable size predicates such as `size:>=500MB`
- CSV export of the currently visible, filtered results
- Cleanup recommendations
- Storage classification
- Protected Windows system paths
- Breadcrumb folder navigation
- Drive usage dashboard
- Background scanning so the JavaFX UI stays responsive
- Refresh and full rescan support
- Safe deletion through the Windows Recycle Bin
- Confirmation dialog before destructive actions
- Protected files never receive an enabled delete action

---

## Screenshots

### Main Interface

![DiskScope Main Interface](screenshots/Screenshot%202026-08-13%20205247.png)

### Storage / Cleanup View

![DiskScope Storage View](screenshots/Screenshot%202026-08-13%20205315.png)

### Additional View

![DiskScope Additional View](screenshots/Screenshot%202026-08-13%20205335.png)

---

## Architecture

```mermaid
flowchart TD
    UI[JavaFX UI]
    DS[DiskScanner]
    FS[FastScanner]
    SS[StorageScanner]
    JNA[JNA]
    WIN[Windows DeviceIoControl]
    NTFS[NTFS / MFT]
    SIZE[NtfsSizeReader]
    FALLBACK[FallbackSizeReader]
    INDEX[SizeIndex / RAM Index]
    CLASSIFY[StorageClassifier]
    DELETE[DeleteManager]
    BIN[Windows Recycle Bin]

    UI --> DS
    DS -->|FAST_NTFS| FS
    DS -->|Fallback| SS
    FS --> JNA
    JNA --> WIN
    WIN --> NTFS
    FS --> SIZE
    SIZE --> FALLBACK
    FS --> INDEX
    DS --> CLASSIFY
    UI --> DELETE
    DELETE --> BIN
    DELETE --> DS
```

`DiskScanner` acts as the scanner facade, so the UI does not need to know whether data came from the optimized NTFS scanner or the recursive Java fallback.

---

## Fast NTFS Scanner

The optimized pipeline is:

```text
JavaFX
  ↓
DiskScanner
  ↓
FastScanner
  ↓
JNA
  ↓
Windows kernel32.dll
  ↓
DeviceIoControl
  ↓
NTFS MFT / USN metadata
```

DiskScope opens the Windows volume, for example:

```text
\\.\C:
```

It then uses Windows filesystem control operations to enumerate NTFS metadata instead of recursively opening every folder.

Important operations include:

```text
FSCTL_QUERY_USN_JOURNAL
FSCTL_ENUM_USN_DATA
FSCTL_GET_NTFS_VOLUME_DATA
FSCTL_GET_NTFS_FILE_RECORD
```

DiskScope decodes file IDs, parent IDs, names, attributes, and logical sizes, then reconstructs paths from MFT parent relationships.

---

## NTFS File Size Resolution

DiskScope retrieves NTFS file records and parses the unnamed `$DATA` attribute to determine logical file size.

Some files store attributes in additional MFT segments. For those, DiskScope follows `$ATTRIBUTE_LIST` references to locate the record containing the file's data attribute.

A small Java NIO fallback using `Files.size(...)` handles the remaining uncommon cases.

Representative development results:

```text
~690,000 files
        ↓
Most sizes resolved directly from NTFS records
        ↓
~23,000 additional files resolved through $ATTRIBUTE_LIST
        ↓
~2,000 uncommon cases
        ↓
Files.size() fallback
        ↓
0 missing sizes
```

---

## RAM-Backed Browsing

After the initial scan, DiskScope builds in-memory indexes for parent/child relationships, path-to-directory lookup, and aggregated folder sizes.

That means opening folders after indexing does not require another recursive scan.

---

## Fast Scanner + Fallback Architecture

DiskScope keeps the original Java scanner as a compatibility path.

```text
DiskScope starts
        ↓
Try FAST_NTFS
        ↓
Raw NTFS access available?
        │
        ├── YES → FastScanner → RAM-backed browsing
        │
        └── NO  → StorageScanner → Java traversal
```

---

## Safety Model

DiskScope separates **disk accounting** from **cleanup recommendations**.

Protected files remain in the internal index so storage totals are accurate, but they are not presented as normal cleanup candidates.

Examples include:

```text
C:\Windows
C:\Program Files
C:\Program Files (x86)
C:\ProgramData
C:\Recovery
C:\System Volume Information

pagefile.sys
hiberfil.sys
swapfile.sys
```

---

## Storage Classification

DiskScope classifies files and folders into categories such as:

```text
USER_DATA
APPLICATION
DEV_TOOL
TEMPORARY_DATA
PROTECTED_SYSTEM
RECYCLE_BIN
UNKNOWN
```

These categories are used to decide whether something can be reviewed, cleaned, requires confirmation, or must remain protected.

---

## Safe Deletion

DiskScope does not permanently erase files directly.

Deletion uses the **Windows Recycle Bin**.

Before deletion, the JavaFX UI shows a confirmation dialog containing the file/folder name, full path, size, and storage classification.

Protected system items cannot reach the destructive action.

---

## Scanner Modes

### FAST_NTFS

Uses direct NTFS volume metadata.

Advantages:

- fast initial indexing
- no repeated recursive traversal
- RAM-backed folder navigation
- efficient largest-file queries

Administrator privileges are normally required because Windows restricts direct volume access.

### JAVA_FALLBACK

Uses the original recursive Java scanner.

It is slower, but keeps DiskScope usable when raw NTFS access is unavailable.

---

## Performance Summary

| Operation | Time |
|---|---:|
| Original recursive full-drive scan | ~12 minutes |
| Raw MFT enumeration | ~4–6 seconds |
| NTFS file-size processing | ~3–4 seconds |
| Folder-size RAM aggregation | ~0.4–0.6 seconds |
| ~2,000-file Java fallback | ~0.2 seconds |
| Complete optimized initial scan | ~9–10 seconds |
| Folder browsing after indexing | Near-instant |

**Approximate initial scan speedup: ~75x**

---

## Tech Stack

### Backend
- Java 21
- Windows NTFS
- Master File Table
- USN metadata
- Windows `DeviceIoControl`
- JNA / JNA Platform
- Java NIO
- Maven

### Frontend
- JavaFX

---

## Main Components

| Class | Responsibility |
|---|---|
| `DiskScanner` | Scanner facade and FAST_NTFS / fallback selection |
| `FastScanner` | NTFS volume access and MFT enumeration |
| `NtfsSizeReader` | Reads logical file sizes from NTFS records |
| `FallbackSizeReader` | Resolves uncommon remaining file sizes |
| `SizeIndex` | Aggregates folder sizes and builds RAM indexes |
| `StorageScanner` | Original recursive Java fallback scanner |
| `StorageClassifier` | Classifies files and folders |
| `DeleteManager` | Safe deletion handling |
| `DiskScopeApp` | JavaFX application entry point |
| `MainView` | Main JavaFX interface |
| `DriveOverviewPane` | Drive storage statistics |

---

## Requirements

- Windows 10 / 11
- Java 21
- Maven
- NTFS drive recommended
- Administrator privileges recommended for `FAST_NTFS`

---

## Running DiskScope

```powershell
git clone https://github.com/FuriousRec/DiskScope.git
cd DiskScope
mvn javafx:run
```

For fast NTFS scanning, run:

```text
Run-DiskScope-Admin.bat
```

A successful native scan displays `FAST_NTFS`. If raw volume access fails, DiskScope switches to the Java fallback scanner.

---

## Filtering results

The result box accepts ordinary case-insensitive words plus size predicates.
Predicates use the same 1024-based units as the table and can be combined with
each other or with text:

```text
video size:>=500MB
temp size:>1GB size:<=10GB
ext:pdf size:>=1MB
backup ext:tar.gz
"annual report" ext:pdf size:>=1MB
kind:file ext:pdf
kind:directory size:>=1GB
```

Spaces inside double quotes are literal, including leading and trailing spaces.
Double quotes match a contiguous, case-insensitive phrase within one name, path,
type or recommendation field: `"annual report"` excludes `annual draft report`.
Combine phrases with ordinary words and predicates; every term must match.
Backslashes stay literal, so `"C:\Users\Francis\Annual Reports"` can search a
Windows path containing spaces. Quoted terms are always text: `"size:>=1GB"`
searches those characters rather than applying a size predicate. Quotes must
surround a whole nonempty term and be separated from other terms by whitespace;
unclosed, empty or joined quotes show guidance and disable export until corrected.
Quote escapes and wildcards are not supported.

Use `kind:file` or `kind:directory` to select rows by their scanned kind,
ignoring case. This uses the directory flag rather than names, extensions or
parent paths. Kind predicates combine with text, phrases and size/extension
predicates; every term must match. Repeating the same kind has no extra effect,
and combining both kinds yields no matches. Quoted `"kind:file"` remains literal
text. Invalid kinds show guidance and disable export until corrected.

Use `ext:pdf` or `ext:.pdf` to match file names ending in `.pdf`, ignoring
case. Directories and parent paths do not match extension predicates.
Compound suffixes such as `ext:tar.gz` are supported. Suffixes accept letters
`a-z`, digits, underscores and hyphens, with dots between components; wildcards
and comma-separated alternatives are rejected with guidance. Every term must
match, including when multiple `ext:` predicates are supplied. The filter acts
on the current view's rows, and CSV export includes only matching rows.

Supported operators are `>`, `>=`, `<`, and `<=`; supported units are `B`,
`KB`, `MB`, `GB`, and `TB`. A malformed `size:` predicate now displays an
actionable example in the result view instead of silently looking like a
valid filter with no matches. CSV export uses the resulting visible rows.

---

## Building

```powershell
mvn clean compile
mvn clean package
```

---

## Testing

The test suite exercises the in-memory `SizeIndex` without requiring NTFS
access. It covers normal ancestor aggregation, corrupt parent cycles, self-referencing
roots and longer cycles in NTFS file queries, unresolved
file sizes, bounded largest-file selection, eligibility before limiting in both
the recursive fallback and synthetic NTFS RAM-query paths, the headless result-filtering
logic (including decimal size thresholds and inclusive/exclusive boundaries),
malformed size-predicate feedback, file-only extension and compound-suffix filtering,
and safe CSV export used by the JavaFX interface. CSV tests cover
quoting, Unicode, UTF-8 output, and spreadsheet-formula neutralization.
Windows-specific tests also verify that cleanup classifications and the
JavaFX protection badges match complete path boundaries. Lookalike locations
such as `RecoveryBackup`, `System Volume InformationBackup`, and user files
whose names begin with `dumpstack` remain reviewable instead of being
misidentified as protected Windows data.

```powershell
mvn verify
```

GitHub Actions compiles the application and runs the tests on Java 21 on both
Ubuntu and Windows for every push and pull request. Synthetic FILE-record tests also exercise resident and nonresident unnamed
`$DATA` parsing without opening a volume. The parser checks the returned record
length and each attribute's own bounds before accepting a logical size; truncated
headers, overflowing lengths and resident payloads outside their attribute
remain unresolved instead of producing misleading totals. The existing size
fallback can then attempt filesystem resolution. Tests include empty resident
files, 64-bit sizes, named streams and later extents. The layout follows
[Microsoft's attribute-record documentation](https://learn.microsoft.com/en-us/windows/win32/devnotes/attribute-record-header).
Native NTFS access still requires Windows and is outside this unit-test suite.

---

## Engineering Challenges

- calling native Windows APIs from Java
- decoding binary NTFS records
- reconstructing full paths from MFT parent relationships
- handling NTFS root-record behavior
- parsing `$DATA`
- following `$ATTRIBUTE_LIST` extension records
- handling uncommon MFT records with a fallback strategy
- aggregating hundreds of thousands of files into folder totals
- preventing expensive recursive fallback scans from accidentally running during fast mode
- invalidating the active index after deletion
- separating filesystem accounting from cleanup safety

---

## Limitations

- Optimized scanning is Windows/NTFS-specific.
- Administrator privileges may be required for direct volume access.
- Benchmark results vary between systems.
- DiskScope currently reports **logical file size**, which may differ from physical allocated size for compressed or sparse files.
- The fallback scanner is significantly slower than the NTFS scanner.

---

## Future Ideas

- incremental updates using the USN Journal
- persistent scan cache
- duplicate-file detection
- file-extension statistics
- physical allocated-size calculation
- sparse/compressed-file analysis
- multi-drive indexing
- background filesystem change monitoring

---

## License

This project is licensed under the MIT License.
