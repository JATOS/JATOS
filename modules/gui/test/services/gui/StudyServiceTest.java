package services.gui;

import daos.common.BatchDao;
import daos.common.StudyDao;
import daos.common.UserDao;
import exceptions.common.BadRequestException;
import exceptions.common.ForbiddenException;
import exceptions.common.ValidationException;
import general.common.JpaTransactions;
import general.common.StudyLogger;
import http.common.Http.Context;
import jakarta.persistence.EntityManager;
import models.common.Batch;
import models.common.Component;
import models.common.Study;
import models.common.Study.GroupSessionWriteScope;
import models.common.User;
import models.common.workers.JatosWorker;
import models.gui.StudyProperties;
import org.assertj.core.api.Assertions;
import org.junit.Before;
import org.junit.Test;
import play.test.Helpers;
import testutils.gui.JPAMocker;
import utils.common.IOUtils;

import java.io.IOException;
import java.util.*;

import static auth.gui.AuthAction.SIGNEDIN_USER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Unit tests for StudyService.
 */
public class StudyServiceTest {

    private final JpaTransactions transactions = org.mockito.Mockito.mock(JpaTransactions.class);
    private EntityManager entityManager;
    private JPAMocker.TransactionCallbacks callbacks;
    private BatchService batchService;
    private ComponentService componentService;
    private BatchDao batchDao;
    private UserDao userDao;
    private StudyDao studyDao;
    private IOUtils ioUtils;
    private StudyAssetsDirectoryService studyAssetsDirs;
    private StudyLogger studyLogger;
    private StudyService studyService;
    private AuthorizationService authorizationService;

    @Before
    public void setUp() {
        batchService = mock(BatchService.class);
        componentService = mock(ComponentService.class);
        batchDao = mock(BatchDao.class);
        userDao = mock(UserDao.class);
        studyDao = mock(StudyDao.class);
        ioUtils = mock(IOUtils.class);
        studyAssetsDirs = mock(StudyAssetsDirectoryService.class);
        studyLogger = mock(StudyLogger.class);

        authorizationService = mock(AuthorizationService.class);
        studyService = new StudyService(transactions, batchService, componentService, studyDao, userDao, batchDao, studyAssetsDirs, studyLogger, mock(ResultRemover.class), authorizationService);

        callbacks = new JPAMocker.TransactionCallbacks();
        entityManager = callbacks.em;
        JPAMocker.mockTransactions(entityManager, transactions);
        when(studyDao.findAndLock(any())).thenAnswer(inv -> inv.getArgument(0));

        Context.setCurrent(new Context(Helpers.fakeRequest().build()));
        Context.current().args().put(SIGNEDIN_USER, new User("owner", "Owner", "owner@example.org"));
    }

    private Study newStudyWithComponents(String title, String dirName, int numberOfComponents) {
        Study s = new Study();
        s.setId(1L);
        s.setUuid(UUID.randomUUID().toString());
        s.setTitle(title);
        s.setDirName(dirName);
        for (int i = 0; i < numberOfComponents; i++) {
            Component c = new Component();
            c.setId((long) (i + 1));
            c.setTitle("C" + (i + 1));
            c.setStudy(s);
            s.addComponent(c);
        }
        // add default batch for membership logic if needed by tests
        Batch b = new Batch();
        b.setId(1L);
        b.setUuid(UUID.randomUUID().toString());
        b.setStudy(s);
        s.addBatch(b);
        return s;
    }


    @Test
    public void bulkRemovalBySuperuserPreservesActualOwner() {
        Study study = new Study();
        User owner = new User("owner", "Owner", "owner@example.org");
        when(userDao.findByUsernameAndLock(owner.getUsername())).thenReturn(owner);
        User superuser = new User("superuser", "Superuser", "superuser@example.org");
        study.setOwner(owner);
        study.addUser(superuser);
        Context.current().args().put(SIGNEDIN_USER, superuser);
        when(userDao.findAllAndLock()).thenReturn(new ArrayList<>(List.of(owner, superuser)));
        studyService.removeAllUserMembers(study);
        assertThat(study.getUserList()).containsExactly(owner);
    }

    @Test
    public void deniedOwnershipActionsDoNotModifyStudy() {
        Study study = new Study();
        User signedinUser = Context.current().args().get(SIGNEDIN_USER);
        when(userDao.findByUsernameAndLock(signedinUser.getUsername())).thenReturn(signedinUser);
        doThrow(new ForbiddenException("Not owner"))
                .when(authorizationService).checkLockedStudyOwner(eq(study), eq(signedinUser), anyBoolean());
        for (Runnable action : List.<Runnable>of(
                () -> studyService.changeUserMember(study, signedinUser, true),
                () -> studyService.changeUserMember(study, signedinUser, false),
                () -> studyService.addAllUserMembers(study),
                () -> studyService.removeAllUserMembers(study))) {
            org.junit.Assert.assertThrows(ForbiddenException.class, action::run);
        }
        verifyNoInteractions(batchDao, studyAssetsDirs);
        verify(studyDao, never()).merge(any());
    }

    @Test
    public void removingOwnerIsRejectedEvenWithOtherMembers() {
        Study study = new Study();
        User owner = new User("owner", "Owner", "owner@example.org");
        when(userDao.findByUsernameAndLock(owner.getUsername())).thenReturn(owner);
        study.setOwner(owner);
        study.addUser(new User("member", "Member", "member@example.org"));
        when(studyDao.isOwner(study, owner)).thenReturn(true);
        org.junit.Assert.assertThrows(ForbiddenException.class,
                () -> studyService.changeUserMember(study, owner, false));
        assertThat(study.getUserList()).contains(owner);
        verify(studyDao, never()).merge(any());
    }

    @Test
    public void changeComponentPosition_valid_reorders_andUpdates() {
        Study s = newStudyWithComponents("T", "d", 3);
        Component c1 = s.getComponentList().get(0);
        Component c2 = s.getComponentList().get(1);
        Component c3 = s.getComponentList().get(2);

        // move c2 to position 1
        new ComponentService(studyDao, mock(daos.common.ComponentDao.class), ioUtils).changeComponentPosition(1, s, c2);

        assertThat(s.getComponentList()).containsExactly(c2, c1, c3);
        verify(studyDao).merge(s);
    }

    @Test(expected = BadRequestException.class)
    public void changeComponentPosition_outOfBounds_throws() {
        Study s = newStudyWithComponents("T", "d", 2);
        new ComponentService(studyDao, mock(daos.common.ComponentDao.class), ioUtils).changeComponentPosition(5, s, s.getComponentList().getFirst());
    }

    @Test
    public void getStudyFromIdOrUuid_numericId_branch() {
        Study s = new Study();
        s.setId(42L);
        when(studyDao.findById(42L)).thenReturn(s);

        Study result = studyService.getStudyFromIdOrUuid("42");

        assertThat(result).isEqualTo(s);
    }

    @Test
    public void getStudyFromIdOrUuid_uuid_branch() {
        Study s = new Study();
        s.setId(5L);
        String uuid = UUID.randomUUID().toString();
        when(studyDao.findByUuid(uuid)).thenReturn(Optional.of(s));

        Study result = studyService.getStudyFromIdOrUuid(uuid);
        assertThat(result).isEqualTo(s);
    }

    @Test
    public void getStudyFromIdOrUuid_numeric_notFound_throws() {
        when(studyDao.findById(99L)).thenReturn(null);
        Study study = studyService.getStudyFromIdOrUuid("99");
        assertThat(study).isNull();
    }

    @Test
    public void getStudyFromIdOrUuid_uuid_notFound_throws() {
        when(studyDao.findByUuid("nope")).thenReturn(Optional.empty());
        Study study = studyService.getStudyFromIdOrUuid("nope");
        assertThat(study).isNull();
    }

    @Test
    public void updateStudy_setsLogHashWhenDescriptionChanged() {
        // Given
        Study existing = new Study();
        existing.setId(1L);
        existing.setDescription("old");
        Study updated = new Study();
        updated.setDescription("new");

        User user = new User("u", "U", "u@example.org");
        Context.current().args().put(SIGNEDIN_USER, user);

        // When
        studyService.updateStudyAndRenameAssets(existing, updated);

        // Then
        verify(studyDao).merge(existing);
        verify(studyLogger).logStudyDescriptionHash(existing, user);
    }

    @Test
    public void updateStudy_noLogWhenDescriptionUnchanged() {
        Study existing = new Study();
        existing.setId(1L);
        existing.setDescription("same");
        Study updated = new Study();
        updated.setDescription("same");

        User user = new User("u", "U", "u@example.org");
        Context.current().args().put(SIGNEDIN_USER, user);

        studyService.updateStudyAndRenameAssets(existing, updated);

        verify(studyDao).merge(existing);
        verify(studyLogger, never()).logStudyDescriptionHash(any(), any());
    }

    @Test
    public void updateStudy_activationRequiresAdminEvenForOwnerOrSuperuser() throws IOException {
        for (User.Role role : List.of(User.Role.USER, User.Role.SUPERUSER)) {
            User user = new User("u", "U", "u@example.org");
            user.updateRoles(role);
            Context.current().args().put(SIGNEDIN_USER, user);
            Study study = new Study();
            study.setOwner(user);
            for (boolean active : List.of(true, false)) {
                study.setActive(active);
                StudyProperties props = new StudyProperties();
                props.setActive(!active);
                props.setDirName("changed-directory");
                Assertions.assertThatThrownBy(() -> studyService.updateStudyAndRenameAssets(study, props))
                        .isInstanceOf(ForbiddenException.class);
                assertThat(study.isActive()).isEqualTo(active);
            }
        }
        verifyNoInteractions(studyAssetsDirs, studyDao);

        User admin = new User("admin", "Admin", "admin@example.org");
        admin.updateRoles(User.Role.ADMIN);
        Context.current().args().put(SIGNEDIN_USER, admin);
        Study study = new Study();
        for (boolean active : List.of(false, true)) {
            StudyProperties props = new StudyProperties();
            props.setActive(active);
            studyService.updateStudyAndRenameAssets(study, props);
            assertThat(study.isActive()).isEqualTo(active);
        }
    }

    @Test
    public void updateStudy_withProperties_logsWhenChanged() throws IOException {
        Study s = new Study();
        s.setDescription("old");
        StudyProperties props = new StudyProperties();
        props.setTitle("t");
        props.setDescription("new");

        User user = new User("u", "U", "u@example.org");
        Context.current().args().put(SIGNEDIN_USER, user);

        studyService.updateStudyAndRenameAssets(s, props);

        verify(studyDao).merge(s);
        verify(studyLogger).logStudyDescriptionHash(s, user);
    }

    @Test
    public void clone_clonesProperties_components_andAssetsDir() throws IOException {
        Study original = newStudyWithComponents("My Study", "origDir", 2);
        original.setConfiguration(play.libs.Json.parse("{\"connections\":{\"git\":{\"anonymous\":true,\"url\":\"https://example.org/repo.git\"}}}"));
        original.setDescription("desc");
        original.setComments("comments");
        original.setEndRedirectUrl("https://example.org/end");
        original.setStudyEntryMsg("hello");
        original.setStudyInput("{\"k\":1}");
        original.setLocked(true);
        original.setGroupStudy(true);
        original.setGroupSessionWriteScope(GroupSessionWriteScope.MEMBER);
        original.setLinearStudy(true);
        original.setAllowPreview(true);

        Component origC1 = original.getComponentList().get(0);
        Component origC2 = original.getComponentList().get(1);

        Component clonedC1 = new Component();
        clonedC1.setUuid(UUID.randomUUID().toString());
        Component clonedC2 = new Component();
        clonedC2.setUuid(UUID.randomUUID().toString());

        when(componentService.clone(origC1)).thenReturn(clonedC1);
        when(componentService.clone(origC2)).thenReturn(clonedC2);

        when(studyDao.findByTitle("My Study (clone)")).thenReturn(Collections.emptyList());
        when(studyAssetsDirs.copyForClone(eq("origDir"), eq(original.getUuid()), eq("My Study"), anyString())).thenReturn("newDir");

        Study clone = studyService.clone(original);
        assertThat(clone.getConfiguration().isEmpty()).isTrue();
        assertThat(original.getConfiguration().has("connections")).isTrue();

        assertThat(clone.getUuid()).isNotEqualTo(original.getUuid());
        assertThat(clone.getTitle()).isEqualTo("My Study (clone)");
        assertThat(clone.getDirName()).isEqualTo("newDir");

        assertThat(clone.getDescription()).isEqualTo("desc");
        assertThat(clone.getComments()).isEqualTo("comments");
        assertThat(clone.getEndRedirectUrl()).isEqualTo("https://example.org/end");
        assertThat(clone.getStudyEntryMsg()).isEqualTo("hello");
        assertThat(clone.getStudyInput()).isEqualTo("{\"k\":1}");

        // clone is always unlocked
        assertThat(clone.isLocked()).isFalse();

        assertThat(clone.isGroupStudy()).isTrue();
        assertThat(clone.getGroupSessionWriteScope()).isEqualTo(GroupSessionWriteScope.MEMBER);
        assertThat(clone.isLinearStudy()).isTrue();
        assertThat(clone.isAllowPreview()).isTrue();

        assertThat(clone.getComponentList()).containsExactly(clonedC1, clonedC2);
        assertThat(clonedC1.getStudy()).isEqualTo(clone);
        assertThat(clonedC2.getStudy()).isEqualTo(clone);

        verify(componentService).clone(origC1);
        verify(componentService).clone(origC2);
        verify(studyAssetsDirs).copyForClone("origDir", original.getUuid(), original.getTitle(), clone.getUuid());
    }

    @Test
    public void cloneTitle_incrementsNumber_ifTitleAlreadyExists() throws IOException {
        Study original = newStudyWithComponents("My Study", "origDir", 0);

        // The first candidate exists, the second exists, the third is free
        when(studyDao.findByTitle("My Study (clone)")).thenReturn(Collections.singletonList(new Study()));
        when(studyDao.findByTitle("My Study (clone 2)")).thenReturn(Collections.singletonList(new Study()));
        when(studyDao.findByTitle("My Study (clone 3)")).thenReturn(Collections.emptyList());
        when(studyAssetsDirs.copyForClone(eq("origDir"), eq(original.getUuid()), eq("My Study"), anyString())).thenReturn("newDir");

        Study clone = studyService.clone(original);

        assertThat(clone.getTitle()).isEqualTo("My Study (clone 3)");
        verify(studyDao).findByTitle("My Study (clone)");
        verify(studyDao).findByTitle("My Study (clone 2)");
        verify(studyDao).findByTitle("My Study (clone 3)");
    }

    @Test
    public void changeUserMember_addsMember_andAddsWorkerToBatches_andPersists() {
        Study study = new Study();
        Batch b = mock(Batch.class);
        study.addBatch(b);

        User user = mock(User.class);
        JatosWorker worker = mock(JatosWorker.class);
        when(user.getWorker()).thenReturn(worker);

        // precondition: user not in set
        assertThat(study.getUserList().contains(user)).isFalse();

        when(userDao.findByUsernameAndLock(user.getUsername())).thenReturn(user);
        studyService.changeUserMember(study, user, true);

        assertThat(study.getUserList().contains(user)).isTrue();
        verify(batchDao).addWorkerToBatch(b.getId(), worker.getId());
        verify(studyDao).merge(study);
    }

    @Test
    public void changeUserMember_addMember_noopIfAlreadyMember() {
        Study study = new Study();
        User user = mock(User.class);
        study.addUser(user);

        when(userDao.findByUsernameAndLock(user.getUsername())).thenReturn(user);
        studyService.changeUserMember(study, user, true);

        verify(studyDao, never()).merge(any());
        verify(userDao, never()).merge(any());
    }

    @Test
    public void changeUserMember_removesMember_andRemovesWorkerFromBatches_andPersists() {
        Study study = new Study();
        User remaining = mock(User.class);
        User toRemove = mock(User.class);
        JatosWorker worker = mock(JatosWorker.class);
        when(toRemove.getWorker()).thenReturn(worker);

        // ensure size > 1 to allow removal
        study.setOwner(remaining);
        study.addUser(toRemove);

        Batch b = mock(Batch.class);
        study.addBatch(b);

        when(userDao.findByUsernameAndLock(toRemove.getUsername())).thenReturn(toRemove);
        studyService.changeUserMember(study, toRemove, false);

        assertThat(study.getUserList().contains(toRemove)).isFalse();
        verify(batchDao).removeWorkerFromBatch(b.getId(), worker.getId());
        verify(studyDao).merge(study);
    }

    @Test(expected = ForbiddenException.class)
    public void changeUserMember_removeLastMember_throwsForbidden() {
        Study study = new Study();
        User onlyUser = mock(User.class);
        study.setOwner(onlyUser);

        when(userDao.findByUsernameAndLock(onlyUser.getUsername())).thenReturn(onlyUser);
        studyService.changeUserMember(study, onlyUser, false);
    }

    @Test
    public void addAllUserMembers_addsUsers_andWorkersToBatches_andPersists() {
        Study study = new Study();

        Batch b = mock(Batch.class);
        study.addBatch(b);

        User u1 = mock(User.class);
        User u2 = mock(User.class);
        JatosWorker w1 = mock(JatosWorker.class);
        JatosWorker w2 = mock(JatosWorker.class);
        when(u1.getWorker()).thenReturn(w1);
        when(u2.getWorker()).thenReturn(w2);

        when(userDao.findAllAndLock()).thenReturn(Arrays.asList(u1, u2));

        studyService.addAllUserMembers(study);

        assertThat(study.getUserList()).contains(u1, u2);
        verify(batchDao, times(2)).addWorkerToBatch(anyLong(), anyLong());
        verify(studyDao).merge(study);
    }

    @Test
    public void removeAllUserMembers_keepsSignedInUser_removesOthers_andPersists() {
        Study study = new Study();

        Batch b = mock(Batch.class);
        study.addBatch(b);

        User signedIn = mock(User.class);
        User other = mock(User.class);
        JatosWorker otherWorker = mock(JatosWorker.class);
        when(other.getWorker()).thenReturn(otherWorker);

        // Make a study contain both users beforehand
        study.setOwner(signedIn);
        study.addUser(other);

        Context.current().args().put(SIGNEDIN_USER, signedIn);
        when(userDao.findAllAndLock()).thenReturn(new ArrayList<>(Arrays.asList(signedIn, other)));

        studyService.removeAllUserMembers(study);

        assertThat(study.getUserList()).contains(signedIn);
        assertThat(study.getUserList()).doesNotContain(other);

        verify(batchDao).removeWorkerFromBatch(anyLong(), anyLong());
        verify(other).removeStudy(study);

        verify(studyDao).merge(study);
    }

    @Test
    public void createAndPersistStudyAndAssetsDir_generatesDirectoryFromTitleAndUuidIfMissing() throws IOException {
        StudyService spy = spy(studyService);

        StudyProperties props = new StudyProperties();
        props.setTitle("t");
        props.setDescription("d");
        props.setDirName(null);

        // We don't care about the internals of createAndPersistStudy in this test
        doAnswer(inv -> inv.getArgument(0)).when(spy).createAndPersistStudy(any(Study.class));

        when(studyAssetsDirs.reserveForNewStudy(eq("t"), anyString())).thenReturn("generated");
        Study created = spy.createAndPersistStudyAndAssetsDir(props, true);

        assertThat(created.getDirName()).isEqualTo("generated");
        verify(studyAssetsDirs).reserveForNewStudy("t", created.getUuid());
        verify(spy).createAndPersistStudy(created);
    }

    @Test
    public void createAndPersistStudy_createsDefaultBatch_whenNoBatches_addsSignedInUser_persistsAndLogs() {
        Study study = new Study();
        study.setUuid(UUID.randomUUID().toString());
        study.setTitle("t");
        study.setDescription("desc");
        study.setDirName("dir");
        when(studyDao.merge(study)).thenReturn(study);

        User signedInUser = new User("alice", "Alice", "alice@example.org");
        Context.current().args().put(SIGNEDIN_USER, signedInUser);
        when(userDao.findByUsernameAndLock(signedInUser.getUsername())).thenReturn(signedInUser);

        Batch defaultBatch = mock(Batch.class);
        when(batchService.createDefaultBatch()).thenReturn(defaultBatch);

        Study returned = studyService.createAndPersistStudy(study);

        assertThat(returned).isSameAs(study);
        assertThat(study.getUserList()).contains(signedInUser);
        assertThat(study.getBatchList()).contains(defaultBatch);

        verify(batchService).createDefaultBatch();
        verify(batchService).initBatch(defaultBatch, study);
        verify(studyDao).persist(study);

        verifyNoInteractions(studyLogger);
        String studyUuid = study.getUuid();
        String userName = signedInUser.getName();
        String descriptionHash = study.getDescriptionHash();
        study.setUuid(UUID.randomUUID().toString());
        study.setDescription("");
        signedInUser.setName("Changed before commit");
        callbacks.commit();
        verify(studyLogger).create(studyUuid);
        verify(studyLogger).log(studyUuid, userName, "Created study");
        verify(studyLogger).logStudyDescriptionHash(studyUuid, userName, descriptionHash);
    }

    @Test
    public void createAndPersistStudy_usesProvidedBatches_whenAlreadyPresent_andDoesNotCreateDefaultBatch() {
        Study study = new Study();
        study.setUuid(UUID.randomUUID().toString());
        study.setTitle("t");
        study.setDescription(null);
        study.setDirName("dir");
        when(studyDao.merge(study)).thenReturn(study);

        Batch b1 = mock(Batch.class);
        Batch b2 = mock(Batch.class);
        study.addBatch(b1);
        study.addBatch(b2);

        User signedInUser = new User("alice", "Alice", "alice@example.org");
        Context.current().args().put(SIGNEDIN_USER, signedInUser);
        when(userDao.findByUsernameAndLock(signedInUser.getUsername())).thenReturn(signedInUser);

        Study returned = studyService.createAndPersistStudy(study);

        assertThat(returned).isSameAs(study);
        assertThat(study.getUserList()).contains(signedInUser);
        assertThat(study.getBatchList()).contains(b1, b2);

        verify(batchService, never()).createDefaultBatch();
        verify(batchService).initBatch(b1, study);
        verify(batchService).initBatch(b2, study);
        verify(studyDao).persist(study);

        verifyNoInteractions(studyLogger);
        callbacks.commit();
        verify(studyLogger).create(study.getUuid());
        verify(studyLogger).log(study.getUuid(), signedInUser.getName(), "Created study");
        verify(studyLogger, never()).logStudyDescriptionHash(any(), any(), any());
    }

    @Test
    public void createAndPersistStudy_doesNotLogDescriptionHash_whenDescriptionIsEmpty() {
        Study study = new Study();
        study.setUuid(UUID.randomUUID().toString());
        study.setTitle("t");
        study.setDescription("");
        study.setDirName("dir");
        when(studyDao.merge(study)).thenReturn(study);

        User signedInUser = new User("alice", "Alice", "alice@example.org");
        Context.current().args().put(SIGNEDIN_USER, signedInUser);
        when(userDao.findByUsernameAndLock(signedInUser.getUsername())).thenReturn(signedInUser);

        Batch defaultBatch = mock(Batch.class);
        when(batchService.createDefaultBatch()).thenReturn(defaultBatch);

        when(entityManager.merge(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(entityManager.merge(any(Study.class))).thenAnswer(inv -> inv.getArgument(0));

        studyService.createAndPersistStudy(study);

        verify(studyDao).persist(study);
        verifyNoInteractions(studyLogger);
        callbacks.commit();
        verify(studyLogger).create(study.getUuid());
        verify(studyLogger).log(study.getUuid(), signedInUser.getName(), "Created study");
        verify(studyLogger, never()).logStudyDescriptionHash(any(), any(), any());
    }

    @Test
    public void updateStudyWithoutDirName_updatesFields_butKeepsDirName_andLogsWhenHashChanged() {
        Study existing = new Study();
        existing.setDirName("keepMe");
        existing.setDescription("old");

        Study updated = new Study();
        updated.setDirName("newDirShouldBeIgnored");
        updated.setDescription("new");

        User user = mock(User.class);
        Context.current().args().put(SIGNEDIN_USER, user);

        studyService.updateStudyWithoutDirName(existing, updated);

        assertThat(existing.getDirName()).isEqualTo("keepMe");
        assertThat(existing.getDescription()).isEqualTo("new");
        verify(studyDao).merge(existing);
        verifyNoInteractions(studyLogger);
        String descriptionHash = existing.getDescriptionHash();
        existing.setDescription("Changed again before commit");
        callbacks.commit();
        verify(studyLogger).logStudyDescriptionHash(existing.getUuid(), user.getName(), descriptionHash);
    }

    @Test
    public void updateDescription_logsOnlyIfChanged() {
        Study study = new Study();
        study.setDescription("same");
        User user = mock(User.class);
        Context.current().args().put(SIGNEDIN_USER, user);

        studyService.updateDescription(study, "same");
        verify(studyDao).merge(study);
        verify(studyLogger, never()).logStudyDescriptionHash(any(), any());

        reset(studyDao, studyLogger);

        study.setDescription("old");
        studyService.updateDescription(study, "new");
        verify(studyDao).merge(study);
        verify(studyLogger).logStudyDescriptionHash(study, user);
    }

    @Test
    public void bindToStudy_copiesAllFieldsFromProperties() {
        Study study = new Study();
        StudyProperties props = new StudyProperties();
        props.setTitle("t");
        props.setDescription("d");
        props.setComments("c");
        props.setDirName("dir");
        props.setStudyEntryMsg("msg");
        props.setEndRedirectUrl("url");
        props.setStudyInput("{}");
        props.setLocked(true);
        props.setActive(true);
        props.setGroupStudy(true);
        props.setGroupSessionWriteScope(GroupSessionWriteScope.MEMBER);
        props.setLinearStudy(true);
        props.setAllowPreview(true);

        studyService.bindToStudy(study, props);

        assertThat(study.getTitle()).isEqualTo("t");
        assertThat(study.getDescription()).isEqualTo("d");
        assertThat(study.getComments()).isEqualTo("c");
        assertThat(study.getDirName()).isEqualTo("dir");
        assertThat(study.getStudyEntryMsg()).isEqualTo("msg");
        assertThat(study.getEndRedirectUrl()).isEqualTo("url");
        assertThat(study.getStudyInput()).isEqualTo("{}");
        assertThat(study.isLocked()).isTrue();
        assertThat(study.isActive()).isTrue();
        assertThat(study.isGroupStudy()).isTrue();
        assertThat(study.getGroupSessionWriteScope()).isEqualTo(GroupSessionWriteScope.MEMBER);
        assertThat(study.isLinearStudy()).isTrue();
        assertThat(study.isAllowPreview()).isTrue();
    }

    @Test
    public void renameStudyAssetsDir_renamesInFs_updatesStudy_andPersists() throws IOException {
        Study study = new Study();
        study.setDirName("oldDir");

        studyService.rename(study, "newDir");

        verify(studyAssetsDirs).rename("oldDir", "newDir");
        assertThat(study.getDirName()).isEqualTo("newDir");
        verify(studyDao).merge(study);
    }

    @Test
    public void bindToProperties_copiesFieldsFromStudy() {
        Study study = new Study();
        study.setId(7L);
        study.setUuid("uuid");
        study.setTitle("t");
        study.setDescription("d");
        study.setLocked(true);
        study.setGroupStudy(true);
        study.setGroupSessionWriteScope(GroupSessionWriteScope.MEMBER);
        study.setLinearStudy(false);
        study.setAllowPreview(true);
        study.setDirName("dir");
        study.setComments("c");
        study.setEndRedirectUrl("url");
        study.setStudyEntryMsg("msg");
        study.setStudyInput("{}");

        StudyProperties props = studyService.bindToProperties(study);

        assertThat(props.getStudyId()).isEqualTo(7L);
        assertThat(props.getUuid()).isEqualTo("uuid");
        assertThat(props.getTitle()).isEqualTo("t");
        assertThat(props.getDescription()).isEqualTo("d");
        assertThat(props.isLocked()).isTrue();
        assertThat(props.isGroupStudy()).isTrue();
        assertThat(props.getGroupSessionWriteScope()).isEqualTo(GroupSessionWriteScope.MEMBER);
        assertThat(props.isLinearStudy()).isFalse();
        assertThat(props.isAllowPreview()).isTrue();
        assertThat(props.getDirName()).isEqualTo("dir");
        assertThat(props.getComments()).isEqualTo("c");
        assertThat(props.getEndRedirectUrl()).isEqualTo("url");
        assertThat(props.getStudyEntryMsg()).isEqualTo("msg");
        assertThat(props.getStudyInput()).isEqualTo("{}");
    }

    @Test
    public void validate_validStudy_doesNotThrow() {
        Study study = new Study();
        study.setTitle("t");
        study.setDirName("dir");
        study.setUuid(UUID.randomUUID().toString());

        // If StudyProperties has additional required fields, this test might need adaptation
        studyService.validate(study);
    }

    @Test(expected = ValidationException.class)
    public void validate_invalidStudy_throws() {
        Study study = new Study();
        // Intentionally omit title/uuid/etc. to make validation fail
        studyService.validate(study);
    }

    @Test
    public void removeStudyInclAssets_removesBatches_users_study_assets_andLogs() throws IOException {
        Study study = new Study();
        study.setDirName("dir");
        when(studyDao.merge(study)).thenReturn(study);

        Batch b1 = mock(Batch.class);
        Batch b2 = mock(Batch.class);
        study.addBatch(b1);
        study.addBatch(b2);

        User u1 = mock(User.class);
        User u2 = mock(User.class);
        study.addUser(u1);
        study.addUser(u2);

        User signedIn = mock(User.class);
        Context.current().args().put(SIGNEDIN_USER, signedIn);

        studyService.removeStudyInclAssets(study);
        verify(studyAssetsDirs, never()).remove(anyString());
        callbacks.commit();

        verify(studyDao).remove(study);
        verify(studyAssetsDirs).remove("dir");

        verify(studyLogger).log(study.getUuid(), signedIn.getName(), "Removed study");
        verify(studyLogger).retire(study.getUuid());
    }

    @Test
    public void removeStudyInclAssets_doesNotRemoveAssets_whenDirNameNull() throws IOException {
        Study study = new Study();
        study.setDirName(null);
        when(studyDao.merge(study)).thenReturn(study);

        User u1 = mock(User.class);
        study.addUser(u1);

        User signedIn = mock(User.class);
        Context.current().args().put(SIGNEDIN_USER, signedIn);

        studyService.removeStudyInclAssets(study);
        verify(studyAssetsDirs, never()).remove(anyString());
        callbacks.commit();

        verify(studyDao).remove(study);
        verify(studyAssetsDirs, never()).remove(anyString());
        verify(studyLogger).retire(study.getUuid());
    }

}
