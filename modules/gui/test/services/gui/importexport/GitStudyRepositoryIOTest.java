package services.gui.importexport;

import exceptions.common.BadRequestException;
import exceptions.common.FieldValidationException;
import general.common.Common;
import models.common.User;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.Transport;
import org.eclipse.jgit.transport.URIish;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import utils.common.GitCredentialsEncryption;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

public class GitStudyRepositoryIOTest {

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();
    private Git git;
    private Path repository;
    private Path tmp;
    private GitStudyRepositoryIO io;
    private final String url = "https://example.org/repo.git";

    @Before
    public void setup() throws Exception {
        repository = temporary.newFolder("repository").toPath();
        tmp = temporary.newFolder("tmp").toPath();
        git = Git.init().setDirectory(repository.toFile()).setInitialBranch("main").call();
        Files.createDirectory(repository.resolve("assets"));
        Files.writeString(repository.resolve("assets/index.html"), "first");
        Files.writeString(repository.resolve("study.jas"), "properties");
        Files.writeString(repository.resolve("README"), "ignored");
        commit();
        io = new GitStudyRepositoryIO() {
            @Override
            protected Transport openTransport(Repository local, String url) throws IOException {
                try {return Transport.open(local, new URIish(repository.toUri().toString()));} catch (
                        java.net.URISyntaxException e) {throw new IOException(e);}
            }
        };
    }

    @After
    public void close() {
        if (git != null) git.close();
    }

    private String commit() throws Exception {
        git.add().addFilepattern(".").call();
        git.add().addFilepattern(".").setUpdate(true).call();
        return git.commit().setMessage("Snapshot").setAuthor("Test", "test@example.org")
                .setCommitter("Test", "test@example.org").call().name();
    }

    private GitCredentialsResolver.ResolvedCredentials anonymous() {
        var props = play.libs.Json.newObject().put("url", url).put("anonymous", true);
        return new GitCredentialsResolver(mock(GitCredentialsEncryption.class)).forStudyCreation(props, new User("user", "User", "u@example.org"));
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    private org.mockito.MockedStatic<Common> configuration() {
        var common = mockStatic(Common.class);
        common.when(Common::getStudyArchiveMaxPropertiesSize).thenReturn(1000000L);
        common.when(Common::getStudyArchiveMaxEntries).thenReturn(50000);
        common.when(Common::getStudyArchiveMaxSize).thenReturn(2000000000L);
        common.when(Common::getStudyConnectionsGitMaxObjectSize).thenReturn(1000000L);
        common.when(Common::getTmpPath).thenReturn(tmp.toString());
        common.when(Common::getStudyConnectionsGitTimeout).thenReturn(java.time.Duration.ofSeconds(30));
        common.when(Common::getStudyConnectionsGitIdentityName).thenReturn("JATOS");
        common.when(Common::getStudyConnectionsGitIdentityEmail).thenReturn("noreply@jatos.org");
        return common;
    }

    private void noStaging() throws IOException {
        try (var files = Files.list(tmp)) {assertEquals(0, files.count());}
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    @Test
    public void usesConfiguredIdentityAndOptionalUserDetails() throws Exception {
        try (var common = configuration()) {
            common.when(Common::getStudyConnectionsGitIdentityName).thenReturn("Configured");
            common.when(Common::getStudyConnectionsGitIdentityEmail).thenReturn("configured@example.org");
            User[] users = {new User("user", "User", "u@example.org"),
                    new User("user", "User", "u@example.org"),
                    new User("user", " ", "u@example.org"),
                    new User("user", "User", null), null};
            String[] names = {"Configured", "User", "Configured", "User", "Configured"};
            String[] emails = {"configured@example.org", "u@example.org", "u@example.org",
                    "configured@example.org", "configured@example.org"};
            for (int i = 0; i < users.length; i++) {
                common.when(Common::isStudyConnectionsGitIdentityUseUserDetails).thenReturn(i != 0);
                try (var access = anonymous(); var destination = io.preparePush(url, "main", access)) {
                    Path staged = Files.createDirectory(destination.fetchedStudy().content().getDirectory().resolve("export"));
                    Files.writeString(staged.resolve("study.jas"), "properties " + i);
                    var result = io.push(destination, url, access, staged, true, false, users[i]);
                    try (var walk = new org.eclipse.jgit.revwalk.RevWalk(git.getRepository())) {
                        var commit = walk.parseCommit(org.eclipse.jgit.lib.ObjectId.fromString(result.commitId()));
                        assertEquals(names[i], commit.getAuthorIdent().getName());
                        assertEquals(emails[i], commit.getAuthorIdent().getEmailAddress());
                        assertEquals(names[i], commit.getCommitterIdent().getName());
                        assertEquals(emails[i], commit.getCommitterIdent().getEmailAddress());
                    }
                }
            }
        }
    }

    @Test
    public void pushesSelectedContentPreservesOtherFilesAndUsesFixedIdentity() throws Exception {
        try (var ignored = configuration(); var access = anonymous()) {
            for (String ref : new String[]{"", "main", "refs/heads/main"}) {
                try (var destination = io.preparePush(url, ref, access)) {
                    Path staged = Files.createDirectory(destination.fetchedStudy().content().getDirectory().resolve("export"));
                    Files.createDirectory(staged.resolve("assets"));
                    Files.writeString(staged.resolve("assets/new.html"), "new");
                    var result = io.push(destination, url, access, staged, false, true, null);
                    try (var walk = new org.eclipse.jgit.revwalk.RevWalk(git.getRepository())) {
                        var commit = walk.parseCommit(org.eclipse.jgit.lib.ObjectId.fromString(result.commitId()));
                        assertEquals("JATOS", commit.getAuthorIdent().getName());
                        assertEquals("noreply@jatos.org", commit.getCommitterIdent().getEmailAddress());
                        assertEquals("Update study content", commit.getFullMessage());
                        assertNotNull(org.eclipse.jgit.treewalk.TreeWalk.forPath(git.getRepository(), "README", commit.getTree()));
                        assertNotNull(org.eclipse.jgit.treewalk.TreeWalk.forPath(git.getRepository(), "study.jas", commit.getTree()));
                        assertNull(org.eclipse.jgit.treewalk.TreeWalk.forPath(git.getRepository(), "assets/index.html", commit.getTree()));
                    }
                    assertEquals(ref.isEmpty(), result.changed());
                }
                noStaging();
            }
        }
    }

    @Test
    public void propertiesOnlyPreservesAssetsAndEmptyAssetsRemovesThem() throws Exception {
        try (var ignored = configuration(); var access = anonymous()) {
            try (var destination = io.preparePush(url, "main", access)) {
                Path staged = Files.createDirectory(destination.fetchedStudy().content().getDirectory().resolve("export"));
                Files.writeString(staged.resolve("study.jas"), "updated properties");
                io.push(destination, url, access, staged, true, false, null);
            }
            try (var fetched = io.stage(url, "main", access)) {
                assertEquals("updated properties", Files.readString(fetched.content().getProperties().orElseThrow()));
                assertEquals("first", Files.readString(fetched.content().getAssets().orElseThrow().resolve("index.html")));
            }
            try (var destination = io.preparePush(url, "main", access)) {
                Path staged = Files.createDirectory(destination.fetchedStudy().content().getDirectory().resolve("export"));
                Files.createDirectory(staged.resolve("assets"));
                assertTrue(io.push(destination, url, access, staged, false, true, null).changed());
            }
            try (var fetched = io.stage(url, "main", access)) {
                assertTrue(fetched.content().getAssets().isEmpty());
                assertEquals("updated properties", Files.readString(fetched.content().getProperties().orElseThrow()));
            }
            noStaging();
        }
    }

    private void emptyRemote() throws Exception {
        git.close();
        repository = temporary.newFolder("empty-remote").toPath();
        git = Git.init().setBare(true).setDirectory(repository.toFile()).setInitialBranch("main").call();
    }

    @Test
    public void pushesInitialCommitToEmptyRepository() throws Exception {
        emptyRemote();
        try (var ignored = configuration(); var access = anonymous()) {
            try (var destination = io.preparePush(url, "main", access)) {
                assertNull(destination.fetchedStudy().commitId());
                assertEquals("refs/heads/main", destination.branch());
                Path staged = Files.createDirectory(destination.fetchedStudy().content().getDirectory().resolve("export"));
                Files.writeString(staged.resolve("study.jas"), "initial properties");
                Files.createDirectory(staged.resolve("assets"));
                Files.writeString(staged.resolve("assets/index.html"), "initial assets");
                var result = io.push(destination, url, access, staged, true, true, null);
                assertTrue(result.changed());
                try (var walk = new org.eclipse.jgit.revwalk.RevWalk(git.getRepository())) {
                    var commit = walk.parseCommit(git.getRepository().resolve("refs/heads/main"));
                    assertEquals(result.commitId(), commit.name());
                    assertEquals(0, commit.getParentCount());
                }
            }
            try (var fetched = io.stage(url, "main", access)) {
                assertEquals("initial properties", Files.readString(fetched.content().getProperties().orElseThrow()));
                assertEquals("initial assets", Files.readString(fetched.content().getAssets().orElseThrow().resolve("index.html")));
            }
            noStaging();
        }
    }

    @Test
    public void rejectsCompetingInitialPush() throws Exception {
        emptyRemote();
        try (var ignored = configuration(); var access = anonymous()) {
            try (var first = io.preparePush(url, "main", access);
                 var second = io.preparePush(url, "main", access)) {
                Path firstExport = Files.createDirectory(first.fetchedStudy().content().getDirectory().resolve("export"));
                Path secondExport = Files.createDirectory(second.fetchedStudy().content().getDirectory().resolve("export"));
                Files.writeString(firstExport.resolve("study.jas"), "first");
                Files.writeString(secondExport.resolve("study.jas"), "second");
                var result = io.push(first, url, access, firstExport, true, false, null);
                assertThrows(exceptions.common.ConflictException.class,
                        () -> io.push(second, url, access, secondExport, true, false, null));
                assertEquals(result.commitId(), git.getRepository().resolve("refs/heads/main").name());
            }
            noStaging();
        }
    }

    @Test
    public void emptyRepositoryRejectsTagsAndPulls() throws Exception {
        emptyRemote();
        try (var ignored = configuration(); var access = anonymous()) {
            assertTrue(assertThrows(FieldValidationException.class, () -> io.preparePush(url, "refs/tags/release", access)).getFieldErrors().containsKey("git.ref"));
            assertTrue(assertThrows(FieldValidationException.class, () -> io.stage(url, "main", access)).getFieldErrors().containsKey("git.ref"));
            noStaging();
        }
    }

    @Test
    public void rejectsTagAndConcurrentRemoteChangeWithoutForcePush() throws Exception {
        git.tag().setName("release").setAnnotated(false).call();
        try (var ignored = configuration(); var access = anonymous()) {
            assertTrue(assertThrows(FieldValidationException.class, () -> io.preparePush(url, "release", access)).getFieldErrors().containsKey("git.ref"));
            assertTrue(assertThrows(FieldValidationException.class, () -> io.preparePush(url, "missing-branch", access)).getFieldErrors().containsKey("git.ref"));
            noStaging();
            try (var destination = io.preparePush(url, "main", access)) {
                Path staged = Files.createDirectory(destination.fetchedStudy().content().getDirectory().resolve("export"));
                Files.writeString(staged.resolve("study.jas"), "new properties");
                Files.writeString(repository.resolve("README"), "concurrent update");
                String remote = commit();
                var error = assertThrows(exceptions.common.ConflictException.class,
                        () -> io.push(destination, url, access, staged, true, false, null));
                assertTrue(error.getMessage().contains("Retry"));
                assertEquals(remote, git.getRepository().resolve("refs/heads/main").name());
            }
            noStaging();
        }
    }

    @Test
    public void pushAuthenticationFailureIsSanitizedAndTemporaryFilesAreRemoved() throws Exception {
        try (var ignored = configuration(); var access = anonymous()) {
            var failing = new GitStudyRepositoryIO() {
                @Override
                protected Transport openTransport(Repository local, String value) throws IOException {
                    throw new org.eclipse.jgit.errors.TransportException("secret-marker authentication failed");
                }
            };
            try (var destination = io.preparePush(url, "main", access)) {
                Path staged = Files.createDirectory(destination.fetchedStudy().content().getDirectory().resolve("export"));
                Files.writeString(staged.resolve("study.jas"), "new properties");
                var error = assertThrows(BadRequestException.class,
                        () -> failing.push(destination, url, access, staged, true, false, null));
                assertFalse(error.getMessage().contains("secret-marker"));
            }
            assertThrows(BadRequestException.class, () -> failing.preparePush(url, "main", access));
            noStaging();
        }
    }

    @Test
    public void rejectsOversizedPushAndCanStillPushAndFetchAtTheLimit() throws Exception {
        try (var common = configuration(); var access = anonymous()) {
            common.when(Common::getStudyConnectionsGitMaxObjectSize).thenReturn(1024L);
            String before = git.getRepository().resolve("main").name();
            try (var destination = io.preparePush(url, "main", access)) {
                Path staged = Files.createDirectory(destination.fetchedStudy().content().getDirectory().resolve("export"));
                Path asset = Files.createDirectory(staged.resolve("assets")).resolve("file");
                Files.write(asset, new byte[1025]);
                assertThrows(GitStudyRepositoryIO.GitStudyException.class,
                        () -> io.push(destination, url, access, staged, false, true, null));
                Files.write(asset, new byte[1024]);
                // A partial push retains the existing ten bytes of study properties.
                common.when(Common::getStudyArchiveMaxSize).thenReturn(1033L);
                assertThrows(GitStudyRepositoryIO.GitStudyException.class,
                        () -> io.push(destination, url, access, staged, false, true, null));
                assertEquals(before, git.getRepository().resolve("main").name());
                common.when(Common::getStudyArchiveMaxSize).thenReturn(1034L);
                io.push(destination, url, access, staged, false, true, null);
            }
            try (var fetched = io.stage(url, "main", access)) {
                assertEquals(1024, Files.size(fetched.content().getAssets().orElseThrow().resolve("file")));
            }
            noStaging();
        }
    }

    @Test
    public void limitsRootStudyPropertiesOnFetchAndPushOnly() throws Exception {
        Files.writeString(repository.resolve("assets/example.jas"), "longer than ten bytes");
        commit();
        try (var common = configuration(); var access = anonymous()) {
            common.when(Common::getStudyArchiveMaxPropertiesSize).thenReturn(9L);
            var error = assertThrows(GitStudyRepositoryIO.GitStudyException.class, () -> io.stage(url, "main", access));
            assertTrue(error.getMessage().contains(".jas"));
            noStaging();
            common.when(Common::getStudyArchiveMaxPropertiesSize).thenReturn(10L);
            try (var destination = io.preparePush(url, "main", access)) {
                Path staged = Files.createDirectory(destination.fetchedStudy().content().getDirectory().resolve("export"));
                Files.writeString(staged.resolve("study.jas"), "elevenbytes");
                assertThrows(GitStudyRepositoryIO.GitStudyException.class,
                        () -> io.push(destination, url, access, staged, true, false, null));
            }
        }
    }

    @Test
    public void countsEveryExtractedPathEvenForIdenticalBlobs() throws Exception {
        Files.writeString(repository.resolve("assets/second.html"), "first");
        commit();
        try (var common = configuration(); var access = anonymous()) {
            // One directory, two five-byte assets and ten bytes of study properties.
            common.when(Common::getStudyArchiveMaxEntries).thenReturn(4);
            common.when(Common::getStudyArchiveMaxSize).thenReturn(20L);
            try (var fetched = io.stage(url, "main", access)) {
                assertTrue(fetched.content().getProperties().isPresent());
            }
            common.when(Common::getStudyArchiveMaxSize).thenReturn(19L);
            assertThrows(BadRequestException.class, () -> io.stage(url, "main", access));
            common.when(Common::getStudyArchiveMaxSize).thenReturn(20L);
            common.when(Common::getStudyArchiveMaxEntries).thenReturn(3);
            assertThrows(BadRequestException.class, () -> io.stage(url, "main", access));
            noStaging();
        }
    }

    @Test
    public void stagesDefaultBranchNamedBranchAndAnnotatedTag() throws Exception {
        String first = git.getRepository().resolve("HEAD").name();
        git.tag().setName("release").setAnnotated(true).setMessage("Release").setTagger(new org.eclipse.jgit.lib.PersonIdent("Test", "test@example.org")).call();
        git.branchCreate().setName("feature").call();
        Files.writeString(repository.resolve("assets/index.html"), "second");
        String second = commit();
        try (var ignored = configuration(); var access = anonymous()) {
            for (String ref : new String[]{"", "main", "refs/heads/main", "feature", "release", "refs/tags/release"}) {
                try (var fetched = io.stage(url, ref, access)) {
                    boolean old = ref.equals("feature") || ref.contains("release");
                    assertEquals(old ? first : second, fetched.commitId());
                    assertEquals(old ? "first" : "second", Files.readString(fetched.content().getAssets().orElseThrow().resolve("index.html")));
                    assertEquals("properties", Files.readString(fetched.content().getProperties().orElseThrow()));
                    assertFalse(Files.exists(fetched.content().getAssets().orElseThrow().resolve(".git")));
                    assertFalse(Files.exists(fetched.content().getAssets().orElseThrow().resolve("README")));
                }
                noStaging();
            }
        }
    }

    @Test
    public void rejectsMissingAmbiguousAndCommitRefs() throws Exception {
        git.tag().setName("main").setAnnotated(false).call();
        try (var ignored = configuration(); var access = anonymous()) {
            for (String ref : new String[]{"missing", "main", git.getRepository().resolve("HEAD").name()})
                assertTrue(assertThrows(FieldValidationException.class, () -> io.stage(url, ref, access)).getFieldErrors().containsKey("git.ref"));
            noStaging();
        }
    }

    @Test
    public void rejectsMultiplePropertiesMissingContentAndSymlinks() throws Exception {
        try (var ignored = configuration(); var access = anonymous()) {
            Files.writeString(repository.resolve("second.jas"), "other");
            commit();
            assertThrows(BadRequestException.class, () -> io.stage(url, "", access));
            noStaging();
            Files.delete(repository.resolve("second.jas"));
            Files.delete(repository.resolve("study.jas"));
            Files.delete(repository.resolve("assets/index.html"));
            commit();
            assertThrows(BadRequestException.class, () -> io.stage(url, "", access));
            noStaging();
            Files.createSymbolicLink(repository.resolve("assets/link"), Path.of("../../outside"));
            commit();
            assertThrows(BadRequestException.class, () -> io.stage(url, "", access));
            noStaging();
        }
    }

    @Test
    public void transportFailuresAndTimeoutsCleanUpWithoutExposingServerDetails() throws Exception {
        try (var ignored = configuration(); var access = anonymous()) {
            for (boolean timeout : new boolean[]{false, true}) {
                var failing = new GitStudyRepositoryIO() {
                    @Override
                    protected Transport openTransport(Repository local, String value) throws IOException {
                        throw new org.eclipse.jgit.errors.TransportException("remote-secret-marker",
                                timeout ? new java.net.SocketTimeoutException("timeout") : new IOException("unavailable"));
                    }
                };
                var error = assertThrows(GitStudyRepositoryIO.GitStudyException.class, () -> failing.stage(url, "", access));
                assertFalse(error.getMessage().contains("remote-secret-marker"));
                assertEquals(timeout, error.getMessage().contains("timed out"));
                noStaging();
            }
        }
    }
}
