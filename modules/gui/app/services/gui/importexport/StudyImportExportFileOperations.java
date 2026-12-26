package services.gui.importexport;

import exceptions.common.BadRequestException;
import exceptions.common.ConflictException;
import general.common.Common;
import general.common.JpaTransactions;
import services.gui.StudyAssetsDirectoryService;
import utils.common.IOUtils;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Filesystem operations for source import/export, including recovery of replaced assets.
 */
@Singleton
public class StudyImportExportFileOperations {

    private static final Set<Path> ACTIVE = ConcurrentHashMap.newKeySet();

    private final JpaTransactions transactions;
    private final StudyAssetsDirectoryService studyAssetsDirs;

    @Inject
    public StudyImportExportFileOperations(JpaTransactions transactions, StudyAssetsDirectoryService studyAssetsDirs) {
        this.transactions = transactions;
        this.studyAssetsDirs = studyAssetsDirs;
    }

    public record ImportExportLock(Path file, FileChannel channel, FileLock lock) implements AutoCloseable {
        @SuppressWarnings("EmptyTryBlock")
        @Override
        public void close() throws IOException {
            try (channel; lock) { /* Close channels before releasing the in-process claim. */ } finally {
                ACTIVE.remove(file);
            }
        }
    }

    /**
     * Locks a study to prevent simultaneous import/export. FileLock coordinates processes; ACTIVE prevents threads in
     * this JVM from opening a second channel. On some systems, closing a second channel could release the first
     * channel's lock.
     */
    public ImportExportLock lock(long studyId) throws IOException {
        Path locks = IOUtils.tmpDir().resolve("study-import-export-locks");
        Files.createDirectories(locks);
        Path file = locks.resolve(studyId + ".lock").toAbsolutePath().normalize();
        if (!ACTIVE.add(file)) throw busy();
        FileChannel channel = null;
        try {
            channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            FileLock lock = channel.tryLock(0, 1, false);
            if (lock == null) throw busy();
            return new ImportExportLock(file, channel, lock);
        } catch (IOException | RuntimeException e) {
            try {if (channel != null) channel.close();} finally {ACTIVE.remove(file);}
            throw e;
        }
    }

    private ConflictException busy() {
        return new ConflictException("This study is already being imported or exported. Try again shortly.");
    }

    /**
     * Rejects source folders that overlap the installed study assets.
     */
    public void checkSourceOutsideAssets(String localFolderPath, String dirName) throws IOException {
        Path source = Path.of(localFolderPath).toRealPath();
        Path target = studyAssetsDirs.resolve(dirName, false);
        if (!Files.exists(target)) return;
        target = target.toRealPath();
        if (source.startsWith(target) || target.startsWith(source.resolve("assets")))
            throw new BadRequestException("The source folder and installed study assets must not overlap.");
    }

    /**
     * Reserve the exact imported name. The installed folder remains live until commit.
     */
    public void replaceAssetsUnderNewName(Path source, String installedName, String importedName) throws IOException {
        Path installed = studyAssetsDirs.resolve(installedName, false);
        boolean installedExists = Files.exists(installed, LinkOption.NOFOLLOW_LINKS);
        Path destination = studyAssetsDirs.resolve(importedName, false);
        try {
            Files.createDirectory(destination);
        } catch (FileAlreadyExistsException e) {
            throw new ConflictException("The imported assets folder name is already in use. Keep the installed name instead.");
        }
        transactions.afterCompletion("Finish archive assets rename",
                () -> {
                    if (installedExists) IOUtils.deleteRecursivelyIfExists(installed);
                },
                () -> IOUtils.deleteRecursivelyIfExists(destination));
        IOUtils.copyRecursively(source, destination);
    }

    private static class ReplacementState {
        boolean oldMoved;
        boolean newMoved;
    }

    /**
     * Copies incoming assets into a temporary "new" directory and keeps the previous assets in "old" for rollback. The
     * temporary directory stays inside the assets root so replacement and restoration can use atomic moves. Commit
     * deletes the backup; rollback restores it. Failed restoration retains the backup for manual recovery.
     */
    public void replaceAssets(Path source, String studyAssetsDirName) throws IOException {
        Path destination = studyAssetsDirs.resolve(studyAssetsDirName, false);
        // This temporary directory has to be in the same filesystem as the destination.
        Path tmp = Files.createTempDirectory(Path.of(Common.getStudyAssetsRootPath()), ".study-import-export-");
        Path replacement = tmp.resolve("new");
        Path backup = tmp.resolve("old");
        // Mutable state captured by the transaction callbacks.
        ReplacementState state = new ReplacementState();
        transactions.afterCompletion("Finish imported study assets",
                () -> IOUtils.deleteRecursivelyIfExists(tmp),
                () -> {
                    if (state.newMoved) IOUtils.deleteRecursivelyIfExists(destination);
                    if (state.oldMoved) Files.move(backup, destination, StandardCopyOption.ATOMIC_MOVE);
                    // Keep the backup for manual recovery if restoring it fails.
                    IOUtils.deleteRecursivelyIfExists(tmp);
                });
        IOUtils.copyRecursively(source, replacement);
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            Files.move(destination, backup, StandardCopyOption.ATOMIC_MOVE);
            state.oldMoved = true;
        }
        Files.move(replacement, destination, StandardCopyOption.ATOMIC_MOVE);
        state.newMoved = true;
    }
}
