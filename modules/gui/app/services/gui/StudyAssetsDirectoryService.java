package services.gui;

import com.google.common.base.Utf8;
import general.common.Common;
import org.apache.commons.lang3.StringUtils;
import utils.common.IOUtils;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.text.BreakIterator;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static exceptions.common.JatosException.unchecked;

/**
 * Names, reserves and manages installed study assets directories.
 */
@Singleton
public class StudyAssetsDirectoryService {

    private final IOUtils ioUtils;

    @Inject
    public StudyAssetsDirectoryService(IOUtils ioUtils) {
        this.ioUtils = ioUtils;
    }

    public boolean exists(String dirName) {
        return Files.exists(IOUtils.generateStudyAssetsPath(dirName));
    }

    /**
     * Gets an existing study assets directory, rejecting links, junctions, and paths outside the assets root.
     */
    public Path resolve(String dirName) throws IOException {
        return resolve(dirName, true);
    }

    /**
     * Resolves a direct child of the real assets root. Existing targets must be directories without links or junctions.
     * Missing targets are allowed only when mustExist is false.
     */
    public Path resolve(String dirName, boolean mustExist) throws IOException {
        Path root = Path.of(Common.getStudyAssetsRootPath()).toRealPath();
        if (dirName == null || dirName.isBlank() || !IOUtils.checkFilename(dirName))
            throw new IOException("Invalid installed study assets directory name.");
        Path target = root.resolve(dirName).normalize();
        if (!root.equals(target.getParent()))
            throw new IOException("Study assets must be a directory inside the assets root.");
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)
                && !IOUtils.isRegularFileOrDirectory(target, true))
            throw new IOException("Installed study assets must be a regular directory, without links or junctions.");
        if (mustExist) return ioUtils.getExistingDirSecurely(target);
        return target;
    }

    /**
     * Remove study assets' directory if exists.
     */
    public void remove(String dirName) throws IOException {
        Path studyAssetsRootPath = Path.of(Common.getStudyAssetsRootPath());
        Path dir = ioUtils.getFileSecurely(studyAssetsRootPath, dirName);
        if (!Files.exists(dir)) {
            return;
        }
        if (!Files.isDirectory(dir)) {
            throw new IOException("Directory path \"" + dir.getFileName().toString() + "\" doesn't lead to a directory.");
        }
        IOUtils.deleteRecursively(dir);
    }

    /**
     * Creates an empty assets directory for a cloned study and returns its name. Appends the first eight characters of
     * the clone's UUID to the original study's assets directory name. If the directory name already ends with a UUID
     * suffix matching the original study's UUID, replaces that suffix instead of appending another one. If the
     * directory name consists solely of the original study's UUID, uses the simplified original study title followed by
     * the clone's UUID prefix.
     */
    public String reserveForClone(String name, String sourceUuid, String sourceTitle,
                                  String cloneUuid) throws IOException {
        // Older studies used the entire UUID instead of a descriptive folder name.
        if (name.equalsIgnoreCase(sourceUuid)) {
            return reserveForNewStudy(sourceTitle, cloneUuid);
        }
        String prefix = matchingUuidSuffix(name, sourceUuid);
        String base = prefix.isEmpty() ? name : name.substring(0, name.length() - prefix.length() - 1);
        return chooseName(base, cloneUuid, null, NamingMode.GENERATE);
    }

    // Capture a possible UUID prefix after the final underscore.
    private static final Pattern UUID_SUFFIX = Pattern.compile("_([0-9a-fA-F]{8,32})$");

    /**
     * Returns the trailing 8 to 32 hexadecimal digits without the underscore if they match the start of the UUID,
     * ignoring case and UUID hyphens. Returns an empty string if there is no match or no base name before the
     * underscore.
     */
    private static String matchingUuidSuffix(String name, String uuid) {
        var suffix = UUID_SUFFIX.matcher(name);
        if (uuid == null || !suffix.find() || suffix.start() == 0) return "";
        String prefix = suffix.group(1);
        return uuid.replace("-", "").regionMatches(true, 0, prefix, 0, prefix.length()) ? prefix : "";
    }

    /**
     * Copies assets into a directory reserved for the clone's own UUID.
     */
    public String copyForClone(String srcDirName, String sourceUuid, String sourceTitle,
                               String cloneUuid) throws IOException {
        Path source = resolve(srcDirName, true);
        String destination = reserveForClone(srcDirName, sourceUuid, sourceTitle, cloneUuid);
        try {
            copyContents(source, destination);
            return destination;
        } catch (IOException | RuntimeException e) {
            try {
                remove(destination);
            } catch (IOException cleanupFailure) {
                e.addSuppressed(cleanupFailure);
            }
            throw e;
        }
    }

    /**
     * PREVIEW checks availability without writing. RESERVE creates the preferred directory if available, adding a
     * suffix on collision. GENERATE creates a directory with a UUID suffix from the first attempt, as required for new
     * studies and clones.
     */
    private enum NamingMode {PREVIEW, RESERVE, GENERATE}

    /**
     * Extract words consisting of Unicode letters, decimal digits and combining marks (e.g. accents and vowel signs).
     * Each word must start with a letter or digit to prevent isolated combining marks from attaching to an underscore.
     */
    private static final Pattern TITLE_WORD = Pattern.compile("[\\p{L}\\p{Nd}][\\p{L}\\p{Nd}\\p{M}]*");

    /**
     * Creates an empty assets directory for a new study and returns its name. Appends the first eight UUID digits to
     * the simplified title and extends the suffix on collision.
     */
    public String reserveForNewStudy(String title, String studyUuid) throws IOException {
        return chooseName(simplifiedTitle(title), studyUuid, null, NamingMode.GENERATE);
    }

    /**
     * Builds the base of a folder name from the NFC-normalized title. Joins Unicode words with single underscores,
     * preserves case and accents, and falls back to 'study' no words remain.
     */
    private String simplifiedTitle(String title) {
        // Discard format controls and variation selectors before composing equivalent spellings.
        String visible = title.replaceAll("[\\p{Cf}\\x{034F}\\x{FE00}-\\x{FE0F}\\x{E0100}-\\x{E01EF}]", "");
        // A keycap emoji is a digit plus an enclosing mark, both otherwise allowed.
        visible = visible.replaceAll("[0-9]\\x{20E3}", " ");
        String normalized = Normalizer.normalize(visible, Normalizer.Form.NFC);
        String base = TITLE_WORD.matcher(normalized).results()
                .map(MatchResult::group).collect(Collectors.joining("_"));
        return base.isEmpty() ? "study" : base;
    }

    /**
     * Determines an available study assets directory name using the same naming and collision resolution rules as the
     * actual study import, without creating a directory. Used to display the proposed directory name in the archive
     * import confirmation dialog. The returned name is not reserved and might become unavailable before the import is
     * confirmed.
     */
    public String previewName(String preferredName, String studyUuid, String title) {
        return unchecked(() -> chooseName(preferredName, studyUuid, title, NamingMode.PREVIEW));
    }

    /**
     * Atomically reserves a directory so concurrent imports cannot overwrite each other.
     */
    public String reserve(String preferredName, String studyUuid) throws IOException {
        return reserve(preferredName, studyUuid, null);
    }

    /**
     * Atomically reserves a directory so concurrent imports cannot overwrite each other.
     */
    public String reserve(String preferredName, String studyUuid, String title) throws IOException {
        return chooseName(preferredName, studyUuid, title, NamingMode.RESERVE);
    }

    /**
     * Returns the first available name, creating the directory unless this is a preview. Imports try the original name
     * first. With a title available, a missing name or an occupied UUID-only name uses the simplified title as the
     * base. On collision, extend a matching UUID suffix or start one with eight digits. Once all digits are used,
     * append a numeric counter. Shorten the base at character boundaries as needed to fit the 255-byte UTF-8 limit.
     */
    private String chooseName(String preferredName, String studyUuid, String title, NamingMode mode) throws IOException {
        Path root = Path.of(Common.getStudyAssetsRootPath());
        String base = preferredName == null || preferredName.isBlank() ? studyUuid : preferredName;
        boolean preview = mode == NamingMode.PREVIEW;
        boolean missingName = preferredName == null && title != null;
        if (!missingName && mode != NamingMode.GENERATE && tryName(root, base, preview)) {
            return base;
        }

        // Keep legacy UUID-only names when available. On collision, avoid repeating the UUID.
        boolean useTitle = title != null && base.equalsIgnoreCase(studyUuid);
        if (useTitle) base = simplifiedTitle(title);

        // Only use filename-safe characters, including for legacy study identifiers.
        String digits = StringUtils.left(studyUuid.replaceAll("[^a-zA-Z0-9]", ""), 32);
        int length = Math.min(8, digits.length());
        // An occupied import name may already contain an extended UUID prefix.
        if (mode != NamingMode.GENERATE && !useTitle) {
            String prefix = matchingUuidSuffix(base, studyUuid);
            if (!prefix.isEmpty()) {
                base = base.substring(0, base.length() - prefix.length() - 1);
                digits = prefix + digits.substring(prefix.length());
                length = prefix.length() + 1;
            }
        }
        int counter = 1;
        while (true) {
            // If even the full UUID is taken, keep it and append a counter.
            String suffix;
            if (digits.isEmpty()) {
                suffix = Integer.toString(counter++);
            } else if (length <= digits.length()) {
                suffix = digits.substring(0, length++);
            } else {
                suffix = digits + "_" + counter++;
            }
            // Leave room for the suffix on filesystems with a 255-byte filename limit.
            int maxBytes = 255 - 1 - suffix.length();
            if (Utf8.encodedLength(base) > maxBytes) {
                BreakIterator characters = BreakIterator.getCharacterInstance(Locale.ROOT);
                characters.setText(base);
                int end = characters.last();
                while (Utf8.encodedLength(base.subSequence(0, end)) > maxBytes) {
                    end = characters.previous();
                }
                base = base.substring(0, end);
                if (useTitle || mode == NamingMode.GENERATE) {
                    base = StringUtils.defaultIfEmpty(StringUtils.stripEnd(base, "_"), "study");
                }
            }
            String name = base + "_" + suffix;
            if (tryName(root, name, preview)) return name;
        }
    }

    /**
     * In a preview, returns whether the candidate path is free. Otherwise, attempts to claim it atomically by creating
     * the directory. An occupied path returns false so the caller can try the next name. Other creation errors
     * propagate to the caller.
     */
    private boolean tryName(Path root, String name, boolean preview) throws IOException {
        Path path = ioUtils.getFileSecurely(root, name);
        if (preview) return !Files.exists(path, LinkOption.NOFOLLOW_LINKS);
        try {
            Files.createDirectory(path);
            return true;
        } catch (FileAlreadyExistsException e) {
            return false;
        }
    }

    public void copyContents(Path assets, String dirName) throws IOException {
        IOUtils.copyRecursively(assets, ioUtils.getFileSecurely(Path.of(Common.getStudyAssetsRootPath()), dirName));
    }

    /**
     * Creates a study assets dir.
     *
     * @param dirName Name of the new study assets dir.
     */
    public void create(String dirName) throws IOException {
        Path studyAssetsRootPath = Path.of(Common.getStudyAssetsRootPath());
        Path dir = ioUtils.getFileSecurely(studyAssetsRootPath, dirName);
        Files.createDirectory(dir);
    }

    /**
     * Renames a study assets dir.
     */
    public void rename(String oldDirName, String newDirName) throws IOException {
        Path oldDir = IOUtils.generateStudyAssetsPath(oldDirName);
        Path newDir = IOUtils.generateStudyAssetsPath(newDirName);
        if (Files.exists(oldDir) && oldDirName.equals(newDirName)) {
            return;
        }
        if (Files.exists(newDir)) {
            throw new IOException("Study assets directory \"" + oldDirName + "\" couldn't be renamed to \"" + newDirName
                    + "\" because the destination already exists.");
        }
        if (!Files.exists(oldDir)) {
            create(newDirName);
            return;
        }
        IOUtils.moveRecursively(oldDir, newDir);
    }

    /**
     * Returns the disk size in Bytes of all files inside the given study assets directory. It does not count the size
     * of directories themselves (e.g., on Linux, each directory takes 4kB).
     */
    public long sizeInBytes(String dirName) {
        try {
            Path path = resolve(dirName);
            if (!Files.exists(path)) return 0;

            try (Stream<Path> stream = Files.walk(path)) {
                long sum = 0L;
                for (Path p : (Iterable<Path>) stream::iterator) {
                    if (Files.isRegularFile(p)) {
                        sum += Files.size(p);
                    }
                }
                return sum;
            }
        } catch (IOException e) {
            return 0;
        }
    }
}
