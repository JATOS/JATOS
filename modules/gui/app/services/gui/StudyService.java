package services.gui;

import com.google.common.base.Strings;
import configuration.common.ConfigurationService;
import daos.common.BatchDao;
import daos.common.StudyDao;
import daos.common.UserDao;
import exceptions.common.ForbiddenException;
import exceptions.common.JatosException;
import exceptions.common.NotFoundException;
import exceptions.common.ValidationException;
import general.common.JpaTransactions;
import general.common.StudyLogger;
import http.common.Http.Context;
import models.common.Batch;
import models.common.Component;
import models.common.Study;
import models.common.User;
import models.common.workers.Worker;
import models.gui.StudyProperties;
import play.Logger;
import play.Logger.ALogger;
import play.data.validation.ValidationError;
import utils.common.StringUtils;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.util.*;
import java.util.stream.Collectors;

import static auth.gui.AuthAction.SIGNEDIN_USER;
import static exceptions.common.JatosException.unchecked;
import static messaging.common.FlashMessagingHelper.INFO;

/**
 * Service class for everything Study related.
 */
@Singleton
public class StudyService {

    private static final ALogger LOGGER = Logger.of(StudyService.class);

    private final JpaTransactions transactions;
    private final AuthorizationService authorizationService;
    private final BatchService batchService;
    private final ComponentService componentService;
    private final StudyDao studyDao;
    private final UserDao userDao;
    private final BatchDao batchDao;
    private final StudyAssetsDirectoryService studyAssetsDirectoryService;
    private final StudyLogger studyLogger;
    private final ResultRemover resultRemover;

    @Inject
    StudyService(JpaTransactions transactions,
                 BatchService batchService,
                 ComponentService componentService,
                 StudyDao studyDao,
                 UserDao userDao,
                 BatchDao batchDao,
                 StudyAssetsDirectoryService studyAssetsDirectoryService,
                 StudyLogger studyLogger,
                 ResultRemover resultRemover,
                 AuthorizationService authorizationService) {
        this.transactions = transactions;
        this.batchService = batchService;
        this.componentService = componentService;
        this.studyDao = studyDao;
        this.userDao = userDao;
        this.batchDao = batchDao;
        this.studyAssetsDirectoryService = studyAssetsDirectoryService;
        this.studyLogger = studyLogger;
        this.resultRemover = resultRemover;
        this.authorizationService = authorizationService;
    }

    public Study cloneAndPersistStudy(Study source) {
        return transactions.withTransaction(em -> {
            Study clone = clone(source);
            String dirName = clone.getDirName();
            transactions.afterCompletion("Clean up assets after failed study cloning", () -> {},
                    () -> studyAssetsDirectoryService.remove(dirName));
            return createAndPersistStudy(clone);
        });
    }

    /**
     * Clones the given Study. Does not clone id, uuid, or date. Generates a new UUID for the clone. Copies the
     * corresponding study assets. Does NOT persist the clone.
     */
    public Study clone(Study study) {
        Study clone = new Study();
        // Generate new UUID for clone
        clone.setUuid(UUID.randomUUID().toString());
        clone.setTitle(cloneTitle(study.getTitle()));
        clone.setDescription(study.getDescription());
        // Copy only exportable settings, excluding Git credentials, anonymous access, and connection locations.
        clone.setConfiguration(ConfigurationService.forExport(study.getConfiguration()));
        clone.setComments(study.getComments());
        clone.setEndRedirectUrl(study.getEndRedirectUrl());
        clone.setStudyEntryMsg(study.getStudyEntryMsg());
        clone.setStudyInput(study.getStudyInput());
        clone.setLocked(false);
        clone.setGroupStudy(study.isGroupStudy());
        clone.setGroupSessionWriteScope(study.getGroupSessionWriteScope());
        clone.setLinearStudy(study.isLinearStudy());
        clone.setAllowPreview(study.isAllowPreview());

        // Clone each component
        for (Component component : study.getComponentList()) {
            Component componentClone = componentService.clone(component);
            clone.addComponent(componentClone);
        }

        // Clone assets directory
        String destDirName = unchecked(() -> studyAssetsDirectoryService.copyForClone(
                study.getDirName(), study.getUuid(), study.getTitle(), clone.getUuid()));
        clone.setDirName(destDirName);

        return clone;
    }

    /**
     * Generates a title for the cloned study by adding '(clone)' and numbers that doesn't exist so far.
     */
    private String cloneTitle(String origTitle) {
        String cloneTitle = origTitle + " (clone)";
        int i = 2;
        while (!studyDao.findByTitle(cloneTitle).isEmpty()) {
            cloneTitle = origTitle + " (clone " + i + ")";
            i++;
        }
        return cloneTitle;
    }

    /**
     * Transfers ownership to an existing member, retaining the previous owner's membership.
     */
    public void changeOwner(Study study, User newOwner) {
        transactions.withTransaction(em -> {
            authorizationService.checkUserExists(newOwner);
            User managedNewOwner = userDao.findByUsernameAndLock(newOwner.getUsername());
            if (managedNewOwner == null) throw new NotFoundException("User doesn't exist.");
            Study managedStudy = studyDao.findAndLock(study);
            User signedinUser = Context.current().args().get(SIGNEDIN_USER);
            authorizationService.checkLockedStudyOwner(managedStudy, signedinUser, true);
            if (!managedStudy.getUserList().contains(managedNewOwner)) {
                throw new ForbiddenException("The new owner must already be a study member.");
            }
            String previousOwner = managedStudy.getOwner().getUsername();
            String nextOwner = managedNewOwner.getUsername();
            if (!previousOwner.equals(nextOwner)) {
                managedStudy.setOwner(managedNewOwner);
                String signedinUserUsername = signedinUser.getUsername();
                Long studyId = managedStudy.getId();
                transactions.afterCommit("Log ownership transfer for study " + studyId,
                        () -> LOGGER.info("User {} transferred study {} ownership from {} to {}",
                                signedinUserUsername, studyId, previousOwner, nextOwner));
            }
        });
    }

    /**
     * Changes the member user in the study. Additionally, changes the user's worker in all of the study's batches.
     * Persisting. The batch-worker relationship is updated in the database only - not in memory.
     */
    public void changeUserMember(Study study, User userToChange, boolean isMember) {
        transactions.withTransaction(em -> {
            User managedUser = userDao.findByUsernameAndLock(userToChange.getUsername());
            if (managedUser == null) throw new NotFoundException("User doesn't exist.");
            Study managedStudy = studyDao.findAndLock(study);
            if (managedStudy == null) throw new NotFoundException("Study doesn't exist.");
            changeLockedUserMember(managedStudy, managedUser, isMember);
        });
    }

    private void changeLockedUserMember(Study study, User userToChange, boolean isMember) {
        User signedinUser = Context.current().args().get(SIGNEDIN_USER);
        boolean leavingStudy = !isMember
                && signedinUser.equals(userToChange)
                && study.getUserList().contains(signedinUser);
        if (!leavingStudy) {
            authorizationService.checkLockedStudyOwner(study, signedinUser, false);
        }
        if (!isMember && study.getOwner().equals(userToChange)) {
            throw new ForbiddenException("Transfer ownership before removing the study owner.");
        }
        Set<User> userList = study.getUserList();
        if (isMember) {
            if (userList.contains(userToChange)) {
                return;
            }
            study.addUser(userToChange);
            Worker workerToAdd = userToChange.getWorker();
            study.getBatchList().forEach(b -> batchDao.addWorkerToBatch(b.getId(), workerToAdd.getId()));
        } else {
            if (!userList.contains(userToChange)) {
                return;
            }
            if (userList.size() == 1) {
                throw new ForbiddenException("A study needs at least one user.");
            }
            study.removeUser(userToChange);
            Worker workerToRemove = userToChange.getWorker();
            study.getBatchList().forEach(b -> batchDao.removeWorkerFromBatch(b.getId(), workerToRemove.getId()));
        }
        studyDao.merge(study);
    }

    /**
     * Adds all users as members to the given study. Additionally, adds all user's Jatos workers to the study's batches.
     * The batch-worker relationship is updated in the database only - not in memory.
     */
    public void addAllUserMembers(Study study) {
        transactions.withTransaction(em -> {
            List<User> users = userDao.findAllAndLock();
            Study managedStudy = studyDao.findAndLock(study);
            addAllLockedUserMembers(managedStudy, users);
        });
    }

    private void addAllLockedUserMembers(Study study, List<User> userList) {
        authorizationService.checkLockedStudyOwner(study, Context.current().args().get(SIGNEDIN_USER), false);
        study.addAllUsers(userList);

        List<Worker> usersWorkerList = userList.stream()
                .map(User::getWorker)
                .collect(Collectors.toList());
        study.getBatchList().forEach(batch ->
                usersWorkerList.forEach(worker ->
                        batchDao.addWorkerToBatch(batch.getId(), worker.getId())));

        studyDao.merge(study);
    }

    /**
     * Removes all member users except the owner, including their workers, from the study's batches.
     */
    public void removeAllUserMembers(Study study) {
        transactions.withTransaction(em -> {
            Study managedStudy = studyDao.findAndLock(study);
            removeAllLockedUserMembers(managedStudy);
        });
    }

    private void removeAllLockedUserMembers(Study study) {
        User signedinUser = Context.current().args().get(SIGNEDIN_USER);
        authorizationService.checkLockedStudyOwner(study, signedinUser, false);
        List<User> usersToRemove = new ArrayList<>(study.getUserList());

        // Never remove the owner. A superuser may perform this operation without being the study owner.
        usersToRemove.remove(study.getOwner());

        List<Worker> usersWorkerList = usersToRemove.stream().map(User::getWorker).collect(Collectors.toList());
        study.getBatchList().forEach(batch ->
                usersWorkerList.forEach(worker ->
                        batchDao.removeWorkerFromBatch(batch.getId(), worker.getId())));

        study.removeAllUsers(usersToRemove);

        studyDao.merge(study);
    }

    public Study createAndPersistStudyAndAssetsDir(StudyProperties props, boolean renameAssets) {
        Study study = new Study();
        bindToStudy(study, props);

        return transactions.withTransaction(em -> {
            if (Strings.isNullOrEmpty(study.getDirName())) {
                study.setDirName(unchecked(() -> studyAssetsDirectoryService.reserveForNewStudy(study.getTitle(), study.getUuid())));
            } else if (renameAssets) {
                study.setDirName(unchecked(() -> studyAssetsDirectoryService.reserve(study.getDirName(), study.getUuid())));
            } else {
                try {
                    studyAssetsDirectoryService.create(study.getDirName());
                } catch (FileAlreadyExistsException e) {
                    throw new ForbiddenException("Cannot create study: a study assets directory with the same name exists already, but 'renameAssets' is set to false.");
                } catch (IOException e) {
                    throw new JatosException(e);
                }
            }
            String dirName = study.getDirName();
            transactions.afterCompletion("Clean up assets after failed study creation", () -> {},
                    () -> studyAssetsDirectoryService.remove(dirName));
            return createAndPersistStudy(study);
        });
    }

    /**
     * Persists the given Study. Creates and persists the default Batch. If the study has components already, it
     * persists them too. Adds the given user to the users of this study.
     */
    public Study createAndPersistStudy(Study study) {
        return transactions.withTransaction(em -> {
            User signedinUser = Context.current().args().get(SIGNEDIN_USER);
            User managedSignedinUser = userDao.findByUsernameAndLock(signedinUser.getUsername());
            if (managedSignedinUser == null) throw new NotFoundException("User doesn't exist.");
            study.setOwner(managedSignedinUser);
            Study managedStudy = studyDao.merge(study);

            if (managedStudy.getBatchList().isEmpty()) {
                // Create a default batch if we have no batch
                Batch defaultBatch = batchService.createDefaultBatch();
                batchService.initBatch(defaultBatch, managedStudy);
                managedStudy.addBatch(defaultBatch);
            } else {
                managedStudy.getBatchList().forEach(b -> batchService.initBatch(b, managedStudy));
            }

            studyDao.persist(managedStudy);

            String studyUuid = managedStudy.getUuid();
            String userName = managedSignedinUser.getName();
            boolean logDescription = !Strings.isNullOrEmpty(managedStudy.getDescription());
            String descriptionHash = managedStudy.getDescriptionHash();
            transactions.afterCommit("Log study creation", () -> {
                studyLogger.create(studyUuid);
                studyLogger.log(studyUuid, userName, "Created study");
                if (logDescription) {
                    studyLogger.logStudyDescriptionHash(studyUuid, userName, descriptionHash);
                }
            });
            return managedStudy;
        });
    }

    /**
     * Update properties of the study with properties of the updatedStudy.
     */
    public void updateStudyAndRenameAssets(Study study, Study updatedStudy) {
        transactions.withTransaction(em -> {
            boolean logStudyDescriptionHash = !Objects.equals(study.getDescriptionHash(), updatedStudy.getDescriptionHash());
            updateStudyCommon(study, updatedStudy);
            study.setDirName(updatedStudy.getDirName());
            studyDao.merge(study);
            User signedinUser = Context.current().args().get(SIGNEDIN_USER);
            if (logStudyDescriptionHash) studyLogger.logStudyDescriptionHash(study, signedinUser);
        });
    }

    /**
     * Update properties of the study with properties of updatedStudy but not Study's field dirName.
     */
    public void updateStudyWithoutDirName(Study study, Study updatedStudy) {
        boolean logStudyDescriptionHash = !Objects.equals(study.getDescriptionHash(), updatedStudy.getDescriptionHash());
        transactions.withTransaction(em -> {
            updateStudyCommon(study, updatedStudy);
            studyDao.merge(study);
            User signedinUser = Context.current().args().get(SIGNEDIN_USER);
            if (logStudyDescriptionHash) {
                String studyUuid = study.getUuid();
                String userName = signedinUser.getName();
                String descriptionHash = study.getDescriptionHash();
                transactions.afterCommit("Log updated study description",
                        () -> studyLogger.logStudyDescriptionHash(studyUuid, userName, descriptionHash));
            }
        });
    }

    private void updateStudyCommon(Study study, Study updatedStudy) {
        if (updatedStudy.hasConfiguration()) {
            // Apply imported configuration while preserving this study's connection locations, Git credentials,
            // and anonymous-access setting. If configuration is omitted, leave the stored configuration unchanged.
            var updatedConfigForExport = ConfigurationService.forExport(updatedStudy.getConfiguration());
            var oldConfig = study.getConfiguration();
            if (oldConfig.has("connections"))
                updatedConfigForExport.set("connections", oldConfig.get("connections"));
            if (oldConfig.has("ai")) updatedConfigForExport.set("ai", oldConfig.get("ai"));
            study.setConfiguration(updatedConfigForExport);
        }
        study.setTitle(updatedStudy.getTitle());
        study.setDescription(updatedStudy.getDescription());
        study.setComments(updatedStudy.getComments());
        study.setStudyEntryMsg(updatedStudy.getStudyEntryMsg());
        study.setEndRedirectUrl(updatedStudy.getEndRedirectUrl());
        study.setStudyInput(updatedStudy.getStudyInput());
        study.setLinearStudy(updatedStudy.isLinearStudy());
        study.setAllowPreview(updatedStudy.isAllowPreview());
        study.setGroupStudy(updatedStudy.isGroupStudy());
        study.setGroupSessionWriteScope(updatedStudy.getGroupSessionWriteScope());
    }

    /**
     * Update Study with given properties and persist.
     */
    public void updateStudyAndRenameAssets(Study study, StudyProperties studyProperties) throws IOException {
        User signedinUser = Context.current().args().get(SIGNEDIN_USER);
        if (study.isActive() != studyProperties.isActive() && !signedinUser.isAdmin()) {
            throw new ForbiddenException("Only administrators can activate or deactivate studies.");
        }
        if (Strings.isNullOrEmpty(studyProperties.getDirName())) {
            // In case the dirName was updated to null or empty, don't use it
            studyProperties.setDirName(study.getDirName());
        }
        if (!Objects.equals(study.getDirName(), studyProperties.getDirName())) {
            studyAssetsDirectoryService.rename(study.getDirName(), studyProperties.getDirName());
        }

        boolean isDescriptionHashChanged = !Objects.equals(study.getDescription(), studyProperties.getDescription());
        bindToStudy(study, studyProperties);
        studyDao.merge(study);

        if (isDescriptionHashChanged) studyLogger.logStudyDescriptionHash(study, signedinUser);
    }

    /**
     * Update Study's description and store a new description hash in the study log
     */
    public void updateDescription(Study study, String description) {
        boolean logStudyDescriptionHash = !Objects.equals(study.getDescription(), description);
        study.setDescription(description);
        studyDao.merge(study);
        User signedinUser = Context.current().args().get(SIGNEDIN_USER);
        if (logStudyDescriptionHash) studyLogger.logStudyDescriptionHash(study, signedinUser);
    }

    /**
     * Binds a study with values of study properties
     */
    public void bindToStudy(Study study, StudyProperties studyProperties) {
        study.setTitle(studyProperties.getTitle());
        study.setDescription(studyProperties.getDescription());
        study.setComments(studyProperties.getComments());
        study.setDirName(studyProperties.getDirName());
        study.setStudyEntryMsg(studyProperties.getStudyEntryMsg());
        study.setEndRedirectUrl(studyProperties.getEndRedirectUrl());
        study.setStudyInput(studyProperties.getStudyInput());
        study.setLocked(studyProperties.isLocked());
        study.setActive(studyProperties.isActive());
        study.setGroupStudy(studyProperties.isGroupStudy());
        study.setGroupSessionWriteScope(studyProperties.getGroupSessionWriteScope());
        study.setLinearStudy(studyProperties.isLinearStudy());
        study.setAllowPreview(studyProperties.isAllowPreview());
    }

    /**
     * Renames the directory in the file system and persists the study's property.
     */
    public void rename(Study study, String newDirName) {
        unchecked(() -> studyAssetsDirectoryService.rename(study.getDirName(), newDirName));
        study.setDirName(newDirName);
        studyDao.merge(study);
    }

    /**
     * Fills a new StudyProperties with values from the given Study.
     */
    public StudyProperties bindToProperties(Study study) {
        StudyProperties studyProperties = new StudyProperties();
        studyProperties.setStudyId(study.getId());
        studyProperties.setUuid(study.getUuid());
        studyProperties.setTitle(study.getTitle());
        studyProperties.setDescription(study.getDescription());
        studyProperties.setDate(study.getDate());
        studyProperties.setLocked(study.isLocked());
        studyProperties.setGroupStudy(study.isGroupStudy());
        studyProperties.setGroupSessionWriteScope(study.getGroupSessionWriteScope());
        studyProperties.setLinearStudy(study.isLinearStudy());
        studyProperties.setAllowPreview(study.isAllowPreview());
        studyProperties.setDirName(study.getDirName());
        studyProperties.setComments(study.getComments());
        studyProperties.setEndRedirectUrl(study.getEndRedirectUrl());
        studyProperties.setStudyEntryMsg(study.getStudyEntryMsg());
        studyProperties.setStudyInput(study.getStudyInput());
        return studyProperties;
    }

    /**
     * Validates the study by converting it to StudyProperties and uses its validate method. Throws ValidationException
     * in case of an error.
     */
    public void validate(Study study) {
        StudyProperties studyProperties = bindToProperties(study);
        if (studyProperties.validate() != null) {
            LOGGER.warn(".validate: " + studyProperties.validate().stream().map(ValidationError::message)
                    .collect(Collectors.joining(", ")));
            throw new ValidationException("Study is invalid");
        }
    }

    /**
     * Removes the given study, its components, component results, study results, group results, and batches and
     * persists the changes to the database. Also deletes the study's assets from the disk.
     */
    public void removeStudyInclAssets(Study study) {
        transactions.withTransaction(em -> {
            // Remove study from all member users
            Study managedStudy = studyDao.findAndLock(study);
            if (managedStudy == null) throw new NotFoundException("Study doesn't exist.");
            for (User user : new ArrayList<>(managedStudy.getUserList())) {
                managedStudy.removeUser(user);
            }

            User signedinUser = Context.current().args().get(SIGNEDIN_USER);
            resultRemover.removeAllStudyResults(managedStudy, signedinUser);
            // Results have been flushed; remaining group, batch and component cascades are now safe.
            studyDao.remove(managedStudy);
            String dirName = managedStudy.getDirName();
            if (dirName != null) {
                transactions.afterCommit("Remove study assets directory " + dirName,
                        () -> studyAssetsDirectoryService.remove(dirName));
            }
            String studyUuid = managedStudy.getUuid();
            String userName = signedinUser.getName();
            transactions.afterCommit("Retire study log " + managedStudy.getId(), () -> {
                studyLogger.log(studyUuid, userName, "Removed study");
                studyLogger.retire(studyUuid);
            });
        });

        Context.current().response().putFlash(INFO, "Study \"" + study.getTitle() + "\" deleted");
    }

    public Study getStudyFromIdOrUuid(String idOrUuid) {
        Optional<Long> studyId = StringUtils.parseLong(idOrUuid.trim());
        if (studyId.isPresent()) {
            return studyDao.findById(studyId.get());
        } else {
            return studyDao.findByUuid(idOrUuid).orElse(null);
        }
    }

}
