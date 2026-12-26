package services.gui;

import general.common.Common;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedStatic;
import utils.common.IOUtils;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mockStatic;

/**
 * Unit tests for StudyAssetsDirectoryService
 */
@SuppressWarnings("ResultOfMethodCallIgnored")
public class StudyAssetsDirectoryServiceTest {

    private final StudyAssetsDirectoryService assets = new StudyAssetsDirectoryService(new IOUtils());

    private static MockedStatic<Common> commonStatic;

    @BeforeClass
    public static void initStatics() {
        commonStatic = mockStatic(Common.class);
    }

    @AfterClass
    public static void tearDownStatics() {
        if (commonStatic != null) commonStatic.close();
    }

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void concurrentReservationsClaimDifferentDirectories() throws Exception {
        Path root = tmp.newFolder("concurrentAssets").toPath();
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        var start = new java.util.concurrent.CyclicBarrier(2);
        java.util.concurrent.Callable<String> reserve = () -> {
            // Mockito static mocks are scoped to the calling thread.
            try (MockedStatic<Common> config = mockStatic(Common.class)) {
                config.when(Common::getStudyAssetsRootPath).thenReturn(root.toString());
                start.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return assets.reserve("shared", "study-uuid");
            }
        };
        try {
            var first = executor.submit(reserve);
            var second = executor.submit(reserve);
            String firstName = first.get(10, java.util.concurrent.TimeUnit.SECONDS);
            String secondName = second.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertNotEquals(firstName, secondName);
            assertTrue(Files.isDirectory(root.resolve(firstName)));
            assertTrue(Files.isDirectory(root.resolve(secondName)));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void newStudyNamesSimplifyTitleAndAlwaysIncludeUuidPrefix() throws Exception {
        Path root = tmp.newFolder("newStudies").toPath();
        commonStatic.when(Common::getStudyAssetsRootPath).thenReturn(root.toString());
        String uuid = "74ce92a5-2250-445e-be6d-efd5ddbc9e61";
        String title = " ../Café  \\ Test: *?\t日本語 🧪 42... ";
        assertEquals("Café_Test_日本語_42_74ce92a5", assets.reserveForNewStudy(title, uuid));
        assertEquals("Café_Test_日本語_42_74ce92a52", assets.reserveForNewStudy(title, uuid));
        assertEquals("study_74ce92a5", assets.reserveForNewStudy("🧪 / !", uuid));
        assertEquals("a".repeat(246) + "_74ce92a5", assets.reserveForNewStudy("a".repeat(255), uuid));
        assertFalse(Files.exists(root.resolve("Café_Test_日本語_42")));
    }

    @Test
    public void generatedNamesNormalizeUnicodeAndKeepCombiningMarks() throws Exception {
        Path root = tmp.newFolder("unicodeStudies").toPath();
        commonStatic.when(Common::getStudyAssetsRootPath).thenReturn(root.toString());
        String uuid = "74ce92a5-2250-445e-be6d-efd5ddbc9e61";
        assertEquals("Café_记忆测试_हिन्दी_74ce92a5",
                assets.reserveForNewStudy("Cafe\u0301 / 记忆\u202E测试 🧪 हिन्दी", uuid));
        assertEquals("Café_记忆测试_हिन्दी_74ce92a52",
                assets.reserveForNewStudy("Café 记忆测试 हिन्दी", uuid));
        assertEquals("实验_٢٠٢٦_74ce92a5", assets.reserveForNewStudy("实验 ❤️ 1️⃣ ٢٠٢٦", uuid));
    }

    @Test
    public void generatedNamesFitUtf8LimitWithoutSplittingCharacters() throws Exception {
        Path root = tmp.newFolder("longUnicodeStudies").toPath();
        commonStatic.when(Common::getStudyAssetsRootPath).thenReturn(root.toString());
        String uuid = "74ce92a5-2250-445e-be6d-efd5ddbc9e61";
        assertEquals("中".repeat(82) + "_74ce92a5", assets.reserveForNewStudy("中".repeat(100), uuid));
        assertEquals("中".repeat(81) + "_74ce92a52", assets.reserveForNewStudy("中".repeat(100), uuid));
        assertEquals("𠀀".repeat(61) + "_74ce92a5", assets.reserveForNewStudy("𠀀".repeat(100), uuid));
        assertEquals("x".repeat(245) + "_74ce92a5", assets.reserveForNewStudy("x".repeat(245) + "q\u0301", uuid));
    }

    @Test
    public void occupiedImportNameExtendsOnlyItsOwnUuidSuffix() throws IOException {
        Path root = tmp.newFolder("importPrefixes").toPath();
        commonStatic.when(Common::getStudyAssetsRootPath).thenReturn(root.toString());
        String uuid = "74ce92a5-2250-445e-be6d-efd5ddbc9e61";
        String original = "Test_74CE92A52";
        assertEquals(original, assets.reserve(original, uuid, "Test"));
        assets.create(original + "2");
        assertEquals(original + "25", assets.previewName(original, uuid, "Test"));
        assertEquals(original + "25", assets.reserve(original, uuid, "Test"));
        String full = "Test_" + uuid.replace("-", "");
        assets.create(full);
        assertEquals(full + "_1", assets.reserve(full, uuid, "Test"));
        String unrelated = "Test_74ce92a5f";
        assets.create(unrelated);
        assertEquals(unrelated + "_74ce92a5", assets.reserve(unrelated, uuid, "Test"));
    }

    @Test
    public void previewAndReservationExtendUuidPrefixUntilFree() throws Exception {
        Path root = tmp.newFolder("prefixAssets").toPath();
        commonStatic.when(Common::getStudyAssetsRootPath).thenReturn(root.toString());
        String uuid = "74ce92a5-2250-445e-be6d-efd5ddbc9e61";
        String digits = uuid.replace("-", "");
        assertEquals("study", assets.reserve("study", uuid));
        for (int length = 8; length <= digits.length(); length++) {
            String expected = "study_" + digits.substring(0, length);
            assertEquals(expected, assets.previewName("study", uuid, "Study"));
            assertFalse(Files.exists(root.resolve(expected)));
            assertEquals(expected, assets.reserve("study", uuid));
        }
        assertEquals("study_" + digits + "_1", assets.reserve("study", uuid));
    }

    @Test
    public void collisionLeavesRoomForSuffixOnLongNames() throws Exception {
        Path root = tmp.newFolder("longAssets").toPath();
        commonStatic.when(Common::getStudyAssetsRootPath).thenReturn(root.toString());
        String base = "a".repeat(255);
        assets.create(base);
        assertEquals("a".repeat(246) + "_74ce92a5",
                assets.reserve(base, "74ce92a5-2250-445e-be6d-efd5ddbc9e61"));
    }

    @Test
    public void reservationUsesStudyUuidAndPreservesOccupiedDirectory() throws Exception {
        Path root = tmp.newFolder("reservedAssets").toPath();
        commonStatic.when(Common::getStudyAssetsRootPath).thenReturn(root.toString());
        assertEquals("study-uuid", assets.reserve(null, "study-uuid"));
        Files.writeString(root.resolve("study-uuid/keep.txt"), "original");
        assertEquals("study-uuid_studyuui", assets.reserve(null, "study-uuid"));
        assertThrows(FileAlreadyExistsException.class, () -> assets.create("study-uuid"));
        assertEquals("original", Files.readString(root.resolve("study-uuid/keep.txt")));
    }

    @Test
    public void testValidatedStudyAssetsPaths() throws Exception {
        Path root = tmp.newFolder("validatedAssets").toPath().toRealPath();
        commonStatic.when(Common::getStudyAssetsRootPath).thenReturn(root.toString());
        assertEquals(root.resolve("missing"), assets.resolve("missing", false));
        assertThrows(IOException.class, () -> assets.resolve("missing"));
        Files.createDirectory(root.resolve("existing"));
        assertEquals(root.resolve("existing"), assets.resolve("existing"));
        for (String name : new String[]{null, "", " ", ".", "..", "../outside", "nested/study"}) {
            assertThrows(IOException.class, () -> assets.resolve(name, false));
            assertThrows(IOException.class, () -> assets.resolve(name));
        }
        Files.writeString(root.resolve("file"), "not a directory");
        assertThrows(IOException.class, () -> assets.resolve("file", false));
        assertThrows(IOException.class, () -> assets.resolve("file"));
    }

    @Test
    public void testStudyAssetsPathsRejectSymbolicLinks() throws Exception {
        Path root = tmp.newFolder("linkedAssets").toPath().toRealPath();
        commonStatic.when(Common::getStudyAssetsRootPath).thenReturn(root.toString());
        Path outside = tmp.newFolder("outsideAssets").toPath().toRealPath();
        try {
            Files.createSymbolicLink(root.resolve("linked"), outside);
        } catch (UnsupportedOperationException | IOException e) {
            org.junit.Assume.assumeNoException("Symbolic links unavailable", e);
        }
        assertThrows(IOException.class, () -> assets.resolve("linked", false));
        assertThrows(IOException.class, () -> assets.resolve("linked"));
        Files.delete(outside);
        assertThrows(IOException.class, () -> assets.resolve("linked", false));
        assertThrows(IOException.class, () -> assets.resolve("linked"));
    }

    @Test
    public void testStudyAssetsDirOperations() throws Exception {
        Path assetsRoot = tmp.newFolder("assetsRoot").toPath();
        commonStatic.when(Common::getStudyAssetsRootPath).thenReturn(assetsRoot.toAbsolutePath().toString());

        // create + check + generateStudyAssetsPath
        String dirName = "studyA";
        assets.create(dirName);
        assertTrue(assets.exists(dirName));
        assertEquals(assetsRoot.resolve(dirName), IOUtils.generateStudyAssetsPath(dirName));

        // previewName
        assertEquals("studyA_74ce92a5", assets.previewName("studyA", "74ce92a5-2250-445e-be6d-efd5ddbc9e61", "Study"));

        // resolve
        Path dir = assets.resolve(dirName);
        assertTrue(Files.exists(dir));

        // rename: rename to new name
        assets.rename("studyA", "studyB");
        assertFalse(Files.exists(assetsRoot.resolve("studyA")));
        assertTrue(Files.exists(assetsRoot.resolve("studyB")));

        // rename: renaming to same name is a no-op
        assets.rename("studyB", "studyB");
        assertTrue(Files.exists(assetsRoot.resolve("studyB")));

        // remove
        assets.remove("studyB");
        assertFalse(Files.exists(assetsRoot.resolve("studyB")));
    }

    @Test
    public void testRemoveStudyAssetsDirDoesNothingIfDirectoryDoesNotExist() throws Exception {
        Path assetsRoot = tmp.newFolder("assetsRootRemoveMissing").toPath();
        commonStatic.when(Common::getStudyAssetsRootPath).thenReturn(assetsRoot.toAbsolutePath().toString());

        assets.remove("missingStudyAssetsDir");

        assertFalse(Files.exists(assetsRoot.resolve("missingStudyAssetsDir")));
    }

    @Test
    public void testRemoveStudyAssetsDirThrowsIfPathIsFile() throws Exception {
        Path assetsRoot = tmp.newFolder("assetsRootRemoveFile").toPath();
        commonStatic.when(Common::getStudyAssetsRootPath).thenReturn(assetsRoot.toAbsolutePath().toString());

        Files.writeString(assetsRoot.resolve("notADirectory"), "file");

        try {
            assets.remove("notADirectory");
            fail("Expected IOException because study assets path is a file");
        } catch (IOException expected) {
            // ok
        }
    }

    @Test
    public void cloneReplacesOnlyMatchingUuidPrefixesAndExtendsOnCollision() throws IOException {
        Path root = tmp.newFolder("cloneNames").toPath();
        commonStatic.when(Common::getStudyAssetsRootPath).thenReturn(root.toString());
        String source = "74ce92a5-2250-445e-be6d-efd5ddbc9e61";
        String clone = "12345678-abcd-445e-be6d-efd5ddbc9e61";
        assertEquals("记忆_12345678", assets.reserveForClone("记忆_74ce92a522", source, "Study", clone));
        assertEquals("记忆_12345678a", assets.reserveForClone("记忆_74CE92A5", source, "Study", clone));
        for (String name : new String[]{"task_deadbeef", "task_74ce92a", "task_74ce92a5f", "task_74ce92a5_notes"}) {
            assets.create(name);
            assertEquals(name + "_12345678", assets.copyForClone(name, source, "Study", clone));
        }
    }

    @Test
    public void legacyCloneUsesTitleOnlyForTheSourceUuidDirectory() throws IOException {
        Path root = tmp.newFolder("legacyClone").toPath();
        commonStatic.when(Common::getStudyAssetsRootPath).thenReturn(root.toString());
        String source = "74ce92a5-2250-445e-be6d-efd5ddbc9e61";
        String clone = "12345678-abcd-445e-be6d-efd5ddbc9e61";
        String title = "记忆 / Test 🧪";
        Path original = Files.createDirectory(root.resolve(source));
        Files.writeString(original.resolve("index.html"), "original");
        String name = assets.copyForClone(source, source, title, clone);
        assertEquals("记忆_Test_12345678", name);
        assertEquals("original", Files.readString(root.resolve(name).resolve("index.html")));
        assertEquals("original", Files.readString(original.resolve("index.html")));
        assertEquals("记忆_Test_12345678a", assets.reserveForClone(source, source, title, clone));
        String other = "abcdef01-2250-445e-be6d-efd5ddbc9e61";
        assertEquals(other + "_12345678", assets.reserveForClone(other, source, title, clone));
    }

    @Test
    public void testCloneStudyAssetsDirectory() throws Exception {
        File assetsRoot = tmp.newFolder("assetsRoot_clone");
        commonStatic.when(Common::getStudyAssetsRootPath).thenReturn(assetsRoot.getAbsolutePath());
        String srcName = "srcStudy";
        assets.create(srcName);
        File srcDir = new File(assetsRoot, srcName);
        // add content
        File sub = new File(srcDir, "sub");
        assertTrue(sub.mkdirs());
        Files.write(new File(srcDir, "a.txt").toPath(), new byte[]{1, 2});
        Files.write(new File(sub, "b.txt").toPath(), new byte[]{3});

        String uuid = "74ce92a5-2250-445e-be6d-efd5ddbc9e61";
        String sourceUuid = "12345678-2250-445e-be6d-efd5ddbc9e61";
        String cloneName = assets.copyForClone(srcName, sourceUuid, "Study", uuid);
        assertEquals(srcName + "_74ce92a5", cloneName);
        File cloneDir = new File(assetsRoot, cloneName);
        assertTrue(cloneDir.isDirectory());
        assertTrue(new File(cloneDir, "a.txt").exists());
        assertTrue(new File(cloneDir, "sub/b.txt").exists());

        String cloneName2 = assets.copyForClone(srcName, sourceUuid, "Study", "74ce92a5-a250-445e-be6d-efd5ddbc9e61");
        assertEquals(srcName + "_74ce92a5a", cloneName2);
    }

    @Test
    public void testRenameStudyAssetsDirCreatesNewDirectoryIfOldDirectoryDoesNotExist() throws Exception {
        Path assetsRoot = tmp.newFolder("assetsRootRenameMissing").toPath();
        commonStatic.when(Common::getStudyAssetsRootPath).thenReturn(assetsRoot.toAbsolutePath().toString());

        assets.rename("missingOldDir", "createdNewDir");

        assertFalse(Files.exists(assetsRoot.resolve("missingOldDir")));
        assertTrue(Files.isDirectory(assetsRoot.resolve("createdNewDir")));
    }

    @Test
    public void testRenameStudyAssetsDirThrowsIfNewDirectoryAlreadyExists() throws Exception {
        Path assetsRoot = tmp.newFolder("assetsRootRenameExisting").toPath();
        commonStatic.when(Common::getStudyAssetsRootPath).thenReturn(assetsRoot.toAbsolutePath().toString());

        assets.create("oldDir");
        assets.create("newDir");

        try {
            assets.rename("oldDir", "newDir");
            fail("Expected IOException because new study assets dir already exists");
        } catch (IOException expected) {
            // ok
        }

        assertTrue(Files.exists(assetsRoot.resolve("oldDir")));
        assertTrue(Files.exists(assetsRoot.resolve("newDir")));
    }

    @Test
    public void testGetStudyAssetsDirSize() throws Exception {
        File assetsRoot = tmp.newFolder("assetsRoot3");
        commonStatic.when(Common::getStudyAssetsRootPath).thenReturn(assetsRoot.getAbsolutePath());
        assets.create("studySize");
        File base = new File(assetsRoot, "studySize");
        File a = new File(base, "a.bin");
        File b = new File(base, "sub/b.bin");
        assertTrue(b.getParentFile().mkdirs());
        Files.write(a.toPath(), new byte[5]);
        Files.write(b.toPath(), new byte[7]);

        long size = assets.sizeInBytes("studySize");
        assertEquals(12, size);
    }

    @Test
    public void testGetStudyAssetsDirSizeReturnsZeroForMissingDirectory() throws Exception {
        Path assetsRoot = tmp.newFolder("assetsRootSizeMissing").toPath();
        commonStatic.when(Common::getStudyAssetsRootPath).thenReturn(assetsRoot.toAbsolutePath().toString());

        assertEquals(0, assets.sizeInBytes("missingStudyAssetsDir"));
    }
}
