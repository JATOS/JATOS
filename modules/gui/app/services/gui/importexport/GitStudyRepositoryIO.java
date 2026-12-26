package services.gui.importexport;

import exceptions.common.BadRequestException;
import exceptions.common.ConflictException;
import exceptions.common.FieldValidationException;
import general.common.Common;
import http.common.HttpUtils;
import models.common.User;
import models.gui.StagedStudySource;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.errors.IncorrectObjectTypeException;
import org.eclipse.jgit.errors.MissingObjectException;
import org.eclipse.jgit.errors.TooLargeObjectInPackException;
import org.eclipse.jgit.errors.TransportException;
import org.eclipse.jgit.internal.storage.file.FileRepository;
import org.eclipse.jgit.lib.*;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileBasedConfig;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.transport.*;
import org.eclipse.jgit.transport.http.HttpConnection;
import org.eclipse.jgit.transport.http.HttpConnectionFactory;
import org.eclipse.jgit.transport.http.JDKHttpConnection;
import org.eclipse.jgit.treewalk.TreeWalk;
import services.gui.importexport.GitCredentialsResolver.ResolvedCredentials;
import utils.common.IOUtils;

import javax.inject.Singleton;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.Serial;
import java.net.Proxy;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Fetches Git study content and pushes selected properties and assets to branches. Reads and writes Git objects
 * directly: no checkout, hooks, submodules, LFS filters, or external Git executable. Studies using LFS for assets are
 * not currently supported. JGit performs the Git operations inside Java; users do not need Git installed.
 */
@Singleton
public class GitStudyRepositoryIO {

    public record FetchedStudy(StagedStudySource content, String commitId) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            content.close();
        }
    }

    /**
     * Downloads a selected Git revision and prepares its study files in a temporary directory. It doesn’t create or
     * modify a JATOS study.
     */
    public FetchedStudy stage(String url, String ref, ResolvedCredentials credentials) throws IOException {
        Path tmpWorkDir = Files.createTempDirectory(IOUtils.tmpDir(), "study-git-");

        try {
            try (Repository repository = new IsolatedRepository(tmpWorkDir.resolve("repository.git"))) {
                repository.create(true);
                repository.getConfig().setString("http", null, "followRedirects", "false");
                repository.getConfig().setBoolean("http", null, "sslVerify", true);

                ObjectId object = fetchRevision(repository, url, ref, credentials);
                return extractStudySource(repository, object, tmpWorkDir, false);
            }
        } catch (IOException | RuntimeException e) {
            try {
                IOUtils.deleteRecursivelyIfExists(tmpWorkDir);
            } catch (IOException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
    }

    /**
     * Holds a fetched branch and its temporary files until preview or push finishes.
     */
    public record PushDestination(Repository repository,
                                  String branch,
                                  FetchedStudy fetchedStudy) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            repository.close();
            fetchedStudy.close();
        }
    }

    /**
     * Holds the outcome after a push.
     */
    public record PushResult(String commitId, boolean changed) {}

    /**
     * Fetches a destination branch, or prepares an initial branch in an empty repository.
     */
    public PushDestination preparePush(String url, String ref, ResolvedCredentials credentials) throws IOException {
        if (ref != null && ObjectId.isId(ref.trim()))
            throw new FieldValidationException("git.ref", "Cannot push to a pinned commit. Select a branch to push.");
        Path work = Files.createTempDirectory(IOUtils.tmpDir(), "study-git-");
        Repository repository = null;
        try {
            repository = new IsolatedRepository(work.resolve("repository.git"));
            repository.create(true);
            repository.getConfig().setString("http", null, "followRedirects", "false");
            repository.getConfig().setBoolean("http", null, "sslVerify", true);
            return fetchPushDestination(repository, work, url, ref, credentials);
        } catch (IOException | RuntimeException e) {
            if (repository != null) repository.close();
            try {
                IOUtils.deleteRecursivelyIfExists(work);
            } catch (IOException cleanup) {
                e.addSuppressed(cleanup);
            }
            checkSizeLimit(e);
            if (e instanceof TransportException)
                throw new GitStudyException("Could not fetch the Git destination. Check repository access, credentials, and the HTTPS connection.");
            throw e;
        }
    }

    /**
     * Opens the remote for reading and closes the transport after preparing the destination.
     */
    private PushDestination fetchPushDestination(Repository repository, Path work, String url, String ref,
                                                 ResolvedCredentials credentials) throws IOException {
        try (Transport transport = openTransport(repository, url.trim())) {
            transport.setCredentialsProvider(credentials);
            transport.setTimeout(credentials.timeout());
            transport.setCheckFetchedObjects(true);
            try (FetchConnection connection = transport.openFetch()) {
                requirePackFetch(connection);
                return prepareDestination(repository, work, connection, ref);
            }
        }
    }

    /**
     * Prepares an initial branch for an empty repository, or fetches the selected existing branch.
     */
    private PushDestination prepareDestination(Repository repository, Path work, FetchConnection connection,
                                               String ref) throws IOException {
        Map<String, Ref> refs = connection.getRefsMap();
        boolean empty = refs.values().stream().noneMatch(remoteRef -> remoteRef.getObjectId() != null
                && !ObjectId.zeroId().equals(remoteRef.getObjectId()));
        if (empty) {
            String branch = initialBranch(refs, ref);
            return new PushDestination(repository, branch,
                    new FetchedStudy(new StagedStudySource(work, null, null), null));
        }

        Ref selected = selectRef(refs, ref);
        // HEAD must identify a branch; matching commit IDs alone cannot identify the default branch.
        Ref branch = selected.getLeaf();
        if (!branch.getName().startsWith(Constants.R_HEADS))
            throw new FieldValidationException("git.ref", "Git push requires a branch. Select a named branch if the default branch cannot be determined; tags support pulling only.");
        connection.fetch(NullProgressMonitor.INSTANCE, List.of(branch), Set.of());
        return new PushDestination(repository, branch.getName(),
                extractStudySource(repository, branch.getObjectId(), work, true));
    }

    /**
     * Replaces selected tree entries, creates a commit, and pushes only if the fetched branch is still current.
     */
    public PushResult push(PushDestination destination, String url, ResolvedCredentials credentials,
                           Path staged, boolean properties, boolean assets, User user) throws IOException {
        Repository repository = destination.repository();
        String commitId = destination.fetchedStudy().commitId();
        ObjectId base = commitId == null ? ObjectId.zeroId() : ObjectId.fromString(commitId);
        try (RevWalk walk = new RevWalk(repository);
             ObjectInserter inserter = repository.newObjectInserter()) {
            RevCommit parent = commitId == null ? null : walk.parseCommit(base);
            ObjectId tree = replaceTree(repository, parent, inserter, staged, properties, assets);
            boolean changed = parent == null || !tree.equals(parent.getTree().getId());
            ObjectId commit = base;
            if (changed) {
                String name = credentials.identityName();
                String email = credentials.identityEmail();
                if (credentials.useUserDetails() && user != null) {
                    if (user.getName() != null && !user.getName().isBlank()) name = user.getName();
                    if (user.getEmail() != null && !user.getEmail().isBlank()) email = user.getEmail();
                }
                var identity = new PersonIdent(name, email);
                var commitBuilder = new CommitBuilder();
                commitBuilder.setTreeId(tree);
                if (parent != null) commitBuilder.setParentId(base);
                commitBuilder.setAuthor(identity);
                commitBuilder.setCommitter(identity);
                commitBuilder.setMessage(parent == null ? "Initialize study content" : "Update study content");
                commit = inserter.insert(commitBuilder);
            }
            inserter.flush();
            if (changed) checkPushLimits(repository, commit, tree);
            pushCommit(repository, url, credentials, destination.branch(), base, commit);
            return new PushResult(commit.name(), changed);
        }
    }

    /**
     * Builds a Git tree from staged content while preserving all unselected file entries.
     */
    private ObjectId replaceTree(Repository repository, RevCommit parent, ObjectInserter inserter,
                                 Path staged, boolean properties, boolean assets) throws IOException {
        var entries = new ArrayList<DirCacheEntry>();
        // Preserve parent entries outside the properties/assets selected for replacement.
        if (parent != null) try (TreeWalk tree = new TreeWalk(repository)) {
            tree.addTree(parent.getTree());
            tree.setRecursive(true);
            while (tree.next()) {
                String path = tree.getPathString();
                if (properties && !path.contains("/") && path.endsWith(".jas")) continue;
                if (assets && (path.equals("assets") || path.startsWith("assets/"))) continue;
                var entry = new DirCacheEntry(path);
                entry.setFileMode(tree.getFileMode(0));
                entry.setObjectId(tree.getObjectId(0));
                entries.add(entry);
            }
        }
        // Store the staged export as Git blobs and add its replacement entries.
        try (var files = Files.walk(staged)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                var entry = new DirCacheEntry(staged.relativize(file).toString().replace('\\', '/'));
                entry.setFileMode(FileMode.REGULAR_FILE);
                long size = Files.size(file);
                checkObjectSize(size);
                try (var input = Files.newInputStream(file)) {
                    entry.setObjectId(inserter.insert(Constants.OBJ_BLOB, size, input));
                }
                entries.add(entry);
            }
        }
        // DirCache requires Git's unsigned UTF-8 path ordering.
        entries.sort((a, b) -> java.util.Arrays.compareUnsigned(a.getRawPath(), b.getRawPath()));
        // Build the new snapshot through an in-memory index, without checking out files.
        DirCache cache = DirCache.newInCore();
        var builder = cache.builder();
        entries.forEach(builder::add);
        builder.finish();
        return cache.writeTree(inserter);
    }

    /**
     * Check the final snapshot, including study files retained by a partial push, before updating the branch.
     */
    private void checkPushLimits(Repository repository, ObjectId commit, ObjectId root) throws IOException {
        var limits = new ExtractionLimits();
        try (var reader = repository.newObjectReader(); var tree = new TreeWalk(reader)) {
            checkObjectSize(reader.getObjectSize(commit, Constants.OBJ_COMMIT));
            checkObjectSize(reader.getObjectSize(root, Constants.OBJ_TREE));
            tree.addTree(root);
            while (tree.next()) {
                boolean properties = tree.getDepth() == 0 && tree.getNameString().endsWith(".jas");
                if (tree.getDepth() == 0 && !properties && !tree.getNameString().equals("assets")) continue;
                long size = reader.getObjectSize(tree.getObjectId(0), tree.getFileMode(0).getObjectType());
                checkObjectSize(size);
                limits.addEntry(tree.isSubtree() ? 0 : size, properties);
                if (tree.isSubtree()) tree.enterSubtree();
            }
        }
    }

    /**
     * Reject objects that JATOS could not fetch again.
     */
    private void checkObjectSize(long size) {
        if (size > Common.getStudyConnectionsGitMaxObjectSize())
            throw new GitStudyException("A Git object exceeds the configured size limit.");
    }

    /**
     * Sends a branch update with the fetched commit as its expected old value, or zero for a new branch.
     */
    private void pushCommit(Repository repository, String url, ResolvedCredentials credentials,
                            String branch, ObjectId base, ObjectId commit) throws IOException {
        try (Transport transport = openTransport(repository, url.trim())) {
            transport.setCredentialsProvider(credentials);
            transport.setTimeout(credentials.timeout());
            var update = new RemoteRefUpdate(repository, null, commit, branch, false, null, base);
            transport.push(NullProgressMonitor.INSTANCE, List.of(update));
            switch (update.getStatus()) {
                case OK, UP_TO_DATE -> {}
                case REJECTED_REMOTE_CHANGED, REJECTED_NONFASTFORWARD ->
                        throw new ConflictException("The remote Git branch changed. Retry the push to fetch its latest content.");
                // Servers may report a race after advertisement as a generic rejection, just like a protected branch.
                case REJECTED_OTHER_REASON -> throw new ConflictException(
                        "Git push was rejected. The branch may have changed or be protected. Check write permissions and branch rules, then retry.");
                default ->
                        throw new BadRequestException("Git push was rejected. Check write permissions, credentials, and branch protection rules.");
            }
        } catch (TransportException e) {
            checkSizeLimit(e);
            // Remote errors may contain credentials or private response bodies; do not return them to clients.
            throw new BadRequestException("Could not push to Git. Check write permissions, credentials, and the HTTPS connection. If the connection was lost, check the remote branch before retrying.");
        }
    }

    /**
     * Fetches the default branch, a branch, a tag or an exact commit and returns its object ID. Closes connections
     * after fetching. Error messages omit remote responses and authentication details.
     */
    private ObjectId fetchRevision(Repository repository, String url, String ref,
                                   ResolvedCredentials credentials) throws IOException {
        String name = ref == null ? "" : ref.trim();
        boolean pinned = ObjectId.isId(name);
        int timeout = credentials.timeout();
        try (Transport transport = openTransport(repository, url.trim())) {
            transport.setCredentialsProvider(credentials);
            transport.setTimeout(timeout);
            transport.setCheckFetchedObjects(true);
            try (FetchConnection connection = transport.openFetch()) {
                requirePackFetch(connection);
                Ref selected = pinned ? selectPinnedCommit(name) : selectRef(connection.getRefsMap(), name);
                connection.fetch(NullProgressMonitor.INSTANCE, List.of(selected), Set.of());
                if (pinned) verifyPinnedCommit(repository, selected.getObjectId());
                return selected.getObjectId();
            }
        } catch (TransportException e) {
            checkSizeLimit(e);
            if (timedOut(e))
                throw new GitStudyException("Git fetch timed out. Retry or increase the configured Git timeout.");
            if (pinned)
                throw new GitStudyException("Could not fetch the pinned commit. Check access and whether the server allows fetching this SHA.");
            throw new GitStudyException("Could not fetch the Git repository using " + credentials.source()
                    + " access. Check the repository URL, access permissions, credentials, and HTTPS connection. Redirects are not followed.");
        }
    }

    /**
     * Copies the fetched revision's .jas file and assets into temporary storage and returns its commit ID.
     */
    private FetchedStudy extractStudySource(Repository repository, ObjectId object, Path tmpWorkDir, boolean allowEmpty) throws IOException {
        try (RevWalk walk = new RevWalk(repository)) {
            var revision = walk.peel(walk.parseAny(object));
            if (!(revision instanceof RevCommit commit))
                throw new GitStudyException("The selected Git ref does not point to a commit.");

            var limits = new ExtractionLimits();
            Path snapshot = Files.createDirectory(tmpWorkDir.resolve("content"));
            Path properties = null;
            Path assets = null;
            try (TreeWalk tree = new TreeWalk(repository)) {
                tree.addTree(commit.getTree());

                while (tree.next()) {
                    String name = tree.getNameString();
                    if (name.endsWith(".jas")) {
                        if (properties != null)
                            throw new GitStudyException("The Git source contains more than one .jas file.");
                        properties = child(snapshot, name);
                        copyBlob(repository, tree, properties, limits, true);
                    } else if (name.equals("assets")) {
                        if (!tree.getFileMode(0).equals(FileMode.TREE))
                            throw new GitStudyException("Git source assets must be a directory, not a link or submodule.");
                        limits.addEntry(0, false);
                        assets = Files.createDirectory(snapshot.resolve("assets"));
                        copyTree(repository, tree.getObjectId(0), assets, limits);
                    }
                }
            }
            if (!allowEmpty && properties == null && assets == null)
                throw new GitStudyException("The Git source must contain a .jas file or an assets/ directory, or both.");
            return new FetchedStudy(new StagedStudySource(tmpWorkDir, properties, assets), commit.name());
        }
    }

    /**
     * Creates an HTTPS transport restricted to the repository's origin. The caller sets credentials and timeout and
     * closes the transport. Tests may use local repositories.
     */
    protected Transport openTransport(Repository repository, String url) throws IOException {
        String origin = HttpUtils.getGitOriginFromRepositoryUrl(url);
        List<String> allowedOrigins = Common.getStudyConnectionsGitAllowedOrigins();
        if (!allowedOrigins.isEmpty() && !allowedOrigins.contains(origin))
            throw new GitStudyException("This Git origin is not allowed by the JATOS administrator.");
        try {
            Transport transport = Transport.open(repository, new URIish(url));
            if (transport instanceof TransportHttp http)
                http.setHttpConnectionFactory(new OriginConnectionFactory(origin));
            return transport;
        } catch (URISyntaxException e) {
            throw new IOException("Invalid Git repository URL.");
        }
    }

    /**
     * Allows HTTP connections only to the repository's HTTPS origin (scheme, host, and port). JGit may discover
     * additional download URLs while fetching objects, so checking the initial repository URL alone is insufficient.
     * Checks each URL before delegating connection creation, preventing authentication headers or cookies from being
     * sent to another origin.
     */
    static class OriginConnectionFactory implements HttpConnectionFactory {

        private final String origin;
        // Number of bytes JGit may still read from HTTP response bodies across all requests in this transport.
        // Opening another connection does not reset the limit. Each new transport gets its own counter.
        private long remaining = Common.getStudyConnectionsGitMaxDownloadSize();

        OriginConnectionFactory(String origin) {
            this.origin = origin;
        }

        /**
         * Checks that each request uses the repository's HTTPS host and port before opening a connection.
         */
        private void check(URL url) throws IOException {
            String destination;
            try {
                destination = HttpUtils.normalizeGitOrigin(url.getProtocol() + "://" + url.getAuthority());
            } catch (IllegalArgumentException e) {
                throw new IOException("Git requests must use the configured HTTPS origin.");
            }
            if (!origin.equals(destination))
                throw new IOException("Git requests must use the configured HTTPS origin.");
        }

        @Override
        public HttpConnection create(URL url) throws IOException {
            return create(url, Proxy.NO_PROXY);
        }

        @Override
        public HttpConnection create(URL url, Proxy proxy) throws IOException {
            check(url);
            return new JDKHttpConnection(url, proxy) {
                @Override
                public InputStream getInputStream() throws IOException {
                    return limit(super.getInputStream());
                }
            };
        }

        /**
         * Counts the bytes JGit reads from this HTTP response and aborts the download if the cumulative limit for this
         * transport is exceeded.
         */
        InputStream limit(InputStream body) {
            return new InputStream() {
                @Override
                public int read() throws IOException {
                    int value = body.read();
                    if (value != -1) {
                        if (remaining == 0) throw new DownloadLimitException();
                        remaining--;
                    }
                    return value;
                }

                @Override
                public int read(byte[] bytes, int offset, int length) throws IOException {
                    if (remaining == 0 && length > 0) return read(); // EOF or limit exceeded
                    int count = body.read(bytes, offset, (int) Math.min(length, remaining));
                    if (count > 0) remaining -= count;
                    return count;
                }

                @Override
                public void close() throws IOException {
                    body.close();
                }
            };
        }
    }

    /**
     * Selects a valid initial branch without inventing a default when the server does not advertise one.
     */
    private String initialBranch(Map<String, Ref> refs, String value) {
        String branch = value == null ? "" : value.trim();
        if (branch.isEmpty()) {
            Ref head = refs.get(Constants.HEAD);
            if (head != null && head.isSymbolic()) branch = head.getLeaf().getName();
        }
        if (branch.isEmpty())
            throw new FieldValidationException("git.ref",
                    "This repository is empty. Configure an initial branch name in Study Connections, e.g. main.");
        if (!branch.startsWith(Constants.R_REFS)) branch = Constants.R_HEADS + branch;
        if (!branch.startsWith(Constants.R_HEADS) || !Repository.isValidRefName(branch))
            throw new FieldValidationException("git.ref", "Git push requires a valid branch name, not a tag.");
        return branch;
    }

    /**
     * Request the exact object even when it is no longer an advertised branch tip.
     */
    private Ref selectPinnedCommit(String sha) {
        return new ObjectIdRef.Unpeeled(Ref.Storage.NETWORK, sha, ObjectId.fromString(sha));
    }

    /**
     * Verify the requested ID itself before extraction can peel an annotated tag.
     */
    private void verifyPinnedCommit(Repository repository, ObjectId id) throws IOException {
        try {
            repository.open(id, Constants.OBJ_COMMIT);
        } catch (MissingObjectException | IncorrectObjectTypeException e) {
            throw new FieldValidationException("git.ref", "The requested SHA must identify an available commit.");
        }
    }

    /**
     * Selects the advertised default branch, named branch, or tag; rejects missing or ambiguous names.
     */
    private Ref selectRef(Map<String, Ref> refs, String value) {
        String name = value == null ? "" : value.trim();
        Ref selected;
        if (name.isEmpty()) {
            selected = refs.get(Constants.HEAD);
        } else if (name.startsWith(Constants.R_HEADS) || name.startsWith(Constants.R_TAGS)) {
            selected = refs.get(name);
        } else {
            Ref branch = refs.get(Constants.R_HEADS + name);
            Ref tag = refs.get(Constants.R_TAGS + name);
            if (branch != null && tag != null)
                throw new FieldValidationException("git.ref", "The name matches both a branch and a tag. Use refs/heads/ or refs/tags/ to select one.");
            selected = branch != null ? branch : tag;
        }
        if (selected == null || selected.getObjectId() == null)
            throw new FieldValidationException("git.ref", "The requested branch or tag does not exist, or the repository has no default branch commit.");
        return selected;
    }

    /**
     * Limits the number of extracted entries and their total size. Many paths can reference the same Git object, so
     * even a small download can expand into a large study on disk.
     */
    private static final class ExtractionLimits {
        private int entries = Common.getStudyArchiveMaxEntries();
        private long bytes = Common.getStudyArchiveMaxSize();

        /**
         * Checks both limits before writing an entry, then deducts one entry and its size in bytes. Pass zero for
         * directories.
         */
        void addEntry(long size, boolean properties) {
            if (properties && size > Common.getStudyArchiveMaxPropertiesSize())
                throw new GitStudyException("The .jas study properties file exceeds the server's size limit.");
            if (entries <= 0 || size > bytes)
                throw new GitStudyException("The Git study exceeds the extracted size or entry limit.");
            entries--;
            bytes -= size;
        }
    }

    /**
     * Recursively extracts a Git directory, skipping .git entries and checking each destination filename.
     */
    private void copyTree(Repository repository, ObjectId id, Path destination, ExtractionLimits limits) throws IOException {
        try (TreeWalk tree = new TreeWalk(repository)) {
            tree.addTree(id);
            while (tree.next()) {
                String name = tree.getNameString();
                if (name.equalsIgnoreCase(".git")) continue;
                Path target = child(destination, name);
                if (tree.getFileMode(0).equals(FileMode.TREE)) {
                    limits.addEntry(0, false);
                    Files.createDirectory(target);
                    copyTree(repository, tree.getObjectId(0), target, limits);
                } else copyBlob(repository, tree, target, limits, false);
            }
        }
    }

    /**
     * Resolves a single filename within its parent directory, rejecting unsafe names or paths that escape it.
     */
    private Path child(Path parent, String name) {
        Path target = parent.resolve(name).normalize();
        if (name.isEmpty()
                || name.equals(".")
                || name.equals("..")
                || name.contains("\\")
                || name.contains(":")
                || !parent.equals(target.getParent()))
            throw new GitStudyException("The Git source contains an unsafe filename.");
        return target;
    }

    /**
     * Writes a regular Git file to a new destination file; rejects symlinks, submodules, and other entry types.
     */
    private void copyBlob(Repository repository, TreeWalk tree, Path destination,
                          ExtractionLimits limits, boolean properties) throws IOException {
        FileMode mode = tree.getFileMode(0);
        if (!mode.equals(FileMode.REGULAR_FILE) && !mode.equals(FileMode.EXECUTABLE_FILE))
            throw new GitStudyException("Git source content must contain regular files and directories, without links or submodules.");
        ObjectLoader blob = repository.open(tree.getObjectId(0), Constants.OBJ_BLOB);
        limits.addEntry(blob.getSize(), properties);
        try (var output = Files.newOutputStream(destination, StandardOpenOption.CREATE_NEW)) {
            blob.copyTo(output);
        }
    }

    /**
     * Requires Smart HTTP so JGit's pack parser can enforce the size limit on each fetched object. Static HTTP mirrors
     * can serve loose objects that bypass the parser.
     */
    private void requirePackFetch(FetchConnection connection) {
        if (!(connection instanceof BasePackFetchConnection))
            throw new GitStudyException("Git study connections require a server supporting Git Smart HTTP.");
    }

    /**
     * Only user-facing messages and credential source labels, never raw transport errors.
     */
    public static final class GitStudyException extends BadRequestException {
        @Serial
        private static final long serialVersionUID = 1L;

        private GitStudyException(String message) {
            super(message);
        }
    }

    private static class DownloadLimitException extends IOException {
        @Serial
        private static final long serialVersionUID = 1L;
    }

    /**
     * Searches the exception chain for a download or object size limit error and reports which limit was exceeded.
     */
    private void checkSizeLimit(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof DownloadLimitException)
                throw new GitStudyException("The Git download exceeds the configured size limit.");
            if (cause instanceof TooLargeObjectInPackException)
                throw new GitStudyException("A Git object exceeds the configured size limit.");
        }
    }

    private boolean timedOut(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause())
            if (cause instanceof InterruptedIOException) return true;
        return false;
    }

    /**
     * Uses only the temporary repository's configuration, without inheriting global Git settings from the computer or
     * container running JATOS (e.g., ~/.gitconfig of the operating-system user running JATOS). This prevents host
     * authentication headers, cookies, redirect rules, or TLS settings from affecting JATOS requests. Credentials and
     * connection settings are supplied explicitly by JATOS.
     */
    private static final class IsolatedRepository extends FileRepository {
        private FileBasedConfig isolated;

        IsolatedRepository(Path directory) throws IOException {
            super(new FileRepositoryBuilder().setGitDir(directory.toFile()).setBare().setup());
        }

        // JGit creates the pack parser through the repository's inserter for every fetch.
        @Override
        public ObjectInserter newObjectInserter() {
            ObjectInserter inserter = super.newObjectInserter();
            return new ObjectInserter.Filter() {
                @Override
                protected ObjectInserter delegate() {
                    return inserter;
                }

                @Override
                public PackParser newPackParser(InputStream input) throws IOException {
                    PackParser parser = super.newPackParser(input);
                    parser.setMaxObjectSizeLimit(Common.getStudyConnectionsGitMaxObjectSize());
                    return parser;
                }
            };
        }

        @Override
        public FileBasedConfig getConfig() {
            if (isolated == null)
                isolated = new FileBasedConfig(getDirectory().toPath().resolve("config").toFile(), getFS());
            return isolated;
        }
    }
}
