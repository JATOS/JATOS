package services.gui;

import auth.gui.PasswordHasher;
import daos.common.BatchDao;
import daos.common.StudyDao;
import daos.common.UserDao;
import daos.common.worker.WorkerDao;
import exceptions.common.ForbiddenException;
import exceptions.common.NotFoundException;
import general.common.Common;
import general.common.JpaTransactions;
import http.common.Http.Context;
import models.common.Study;
import models.common.User;
import models.common.User.AuthMethod;
import models.common.User.Role;
import models.common.workers.JatosWorker;
import models.gui.NewUserProperties;
import models.gui.UserProperties;
import org.hibernate.Hibernate;
import play.Logger;
import play.data.Form;
import play.data.validation.Constraints.Validatable;
import play.data.validation.ValidationError;
import services.gui.importexport.GitCredentialsService;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.sql.Timestamp;
import java.util.*;

import static auth.gui.AuthAction.SIGNEDIN_USER;

/**
 * Service class for everything User related.
 */
@Singleton
public class UserService {

    private static final Logger.ALogger LOGGER = Logger.of(UserService.class);

    /**
     * Default admin username; the admin user is created during the first initialization of JATOS; don't confuse the
     * admin user with the Role ADMIN
     */
    public static final String ADMIN_USERNAME = "admin";

    private final JpaTransactions transactions;
    private final StudyService studyService;
    private final UserDao userDao;
    private final StudyDao studyDao;
    private final WorkerDao workerDao;
    private final BatchDao batchDao;
    private final GitCredentialsService gitCredentialsService;

    @Inject
    UserService(JpaTransactions transactions,
                StudyService studyService,
                UserDao userDao,
                StudyDao studyDao,
                WorkerDao workerDao,
                BatchDao batchDao,
                GitCredentialsService gitCredentialsService) {
        this.transactions = transactions;
        this.studyService = studyService;
        this.userDao = userDao;
        this.studyDao = studyDao;
        this.workerDao = workerDao;
        this.batchDao = batchDao;
        this.gitCredentialsService = gitCredentialsService;
    }

    /**
     * Retrieves the user with the given username from the DB.
     */
    public User retrieveUser(String username) {
        User user = userDao.findByUsername(username);
        if (user == null) {
            throw new NotFoundException("An user with username \"" + username + "\" doesn't exist.");
        }
        return user;
    }

    public User registerUser(NewUserProperties newUserProperties) {
        User user = userDao.findByUsername(newUserProperties.getUsername());
        if (user != null) {
            throw new ForbiddenException("User exists already");
        }
        return bindToUserAndPersist(newUserProperties);
    }

    /**
     * Creates a user, sets password hash and persists them. Creates and persists a JatosWorker for the user.
     */
    public User bindToUserAndPersist(NewUserProperties props) {
        return transactions.withTransaction((em) -> {
            User user = new User(props.getUsername(),
                    props.getName(),
                    props.getEmail(),
                    props.getRole());
            String password = props.getPassword();
            AuthMethod authMethod = props.getAuthMethod();
            return createAndPersistUser(user, password, false, authMethod);
        });
    }

    public UserProperties bindToProperties(User user) {
        UserProperties model = new UserProperties();
        model.setId(user.getId());
        model.setUsername(user.getUsername());
        model.setName(user.getName());
        model.setEmail(user.getEmail());
        model.setActive(user.isActive());
        return model;
    }

    /**
     * Creates a user, sets password hash and persists them. Creates and persists a JatosWorker for the user.
     */
    public User createAndPersistUser(User user, String password, boolean adminRole, AuthMethod authMethod) {
        transactions.withTransaction(em -> {
            user.setAuthMethod(authMethod);

            // Set password only if DB authentication
            if (authMethod == AuthMethod.DB) {
                String passwordHash = PasswordHasher.hash(password);
                user.setPasswordHash(passwordHash);
            }

            // Every user has a JatosWorker
            JatosWorker worker = new JatosWorker(user);
            user.setWorker(worker);

            // Every user has the Role USER
            user.updateRoles(Role.USER);
            if (adminRole) {
                user.updateRoles(Role.ADMIN);
            }

            workerDao.persist(worker);
            userDao.persist(user);

            // We have to flush and refresh the user to get the ID
            em.flush();
            userDao.refresh(user);
            // Although it is empty, we need to initialize user's study list
            Hibernate.initialize(user.getStudyList());
        });
        return user;
    }

    public void updateUserSettings(User user, UserProperties props) {
        if (props.getGit() != null) gitCredentialsService.patchUserGit(props.getGit());

        user.setName(props.getName());
        user.setEmail(props.getEmail());
        user.setActive(props.isActive());
        if (props.getPassword() != null) {
            String newPasswordHash = PasswordHasher.hash(props.getPassword());
            user.setPasswordHash(newPasswordHash);
            userDao.mergeAndRevokeSessions(user);
        } else {
            userDao.merge(user);
        }
    }

    /**
     * Change password and persist user.
     */
    public void updatePassword(User user, String newPassword) {
        String newPasswordHash = PasswordHasher.hash(newPassword);
        user.setPasswordHash(newPasswordHash);
        userDao.mergeAndRevokeSessions(user);
    }

    public void toggleActive(String normalizedUsername, boolean active) {
        User user = retrieveUser(normalizedUsername);
        toggleActive(user, active);
    }

    public void toggleActive(User user, boolean active) {
        User signedinUser = Context.current().args().get(SIGNEDIN_USER);
        if (user.equals(signedinUser)) {
            throw new ForbiddenException("A user is not allowed to deactivate themselves.");
        }
        if (user.getUsername().equals(ADMIN_USERNAME)) {
            throw new ForbiddenException("It is not possible to deactivate user 'admin'.");
        }
        user.setActive(active);
        userDao.merge(user);
    }

    /**
     * Adds or removes the SUPERUSER role of the user with the given username and persists the change.
     */
    public Set<Role> changeSuperuserRole(String normalizedUsername, boolean superuser) {
        if (!Common.isUserRoleAllowSuperuser()) throw new ForbiddenException("Superuser role is not allowed");
        User user = retrieveUser(normalizedUsername);
        if (superuser) {
            user.updateRoles(Role.SUPERUSER);
        } else {
            user.removeRole(Role.SUPERUSER);
        }
        userDao.merge(user);
        return user.getRoleList();
    }

    /**
     * Adds or removes an ADMIN role of the user with the given username and persists the change. If the parameter admin
     * is true, the ADMIN role will be set, and if it's false, it will be removed. Returns true if the user has the role
     * in the end - or false if he hasn't.
     */
    public Set<Role> changeAdminRole(String normalizedUsername, Boolean admin) {
        User user = retrieveUser(normalizedUsername);
        User signedinUser = Context.current().args().get(SIGNEDIN_USER);
        if (user.equals(signedinUser)) {
            throw new ForbiddenException("You cannot remove your own administrator role. Ask another administrator to remove it.");
        }
        if (user.getUsername().equals(ADMIN_USERNAME)) {
            throw new ForbiddenException("You cannot remove the administrator role from the 'admin' account.");
        }

        if (admin) {
            user.updateRoles(Role.ADMIN);
        } else {
            user.removeRole(Role.ADMIN);
        }
        userDao.merge(user);
        return user.getRoleList();
    }

    public void setLastSignin(String normalizedUsername) {
        transactions.withTransaction(em -> {
            User user = userDao.findByUsername(normalizedUsername);
            user.setLastLogin(new Timestamp(new Date().getTime()));
            userDao.merge(user);
        });
    }

    /**
     * Removes a user and any studies that have no more users after removal. Studies with no users are deleted
     * completely (including assets and results).
     */
    public List<OwnershipReassignment> removeUser(String normalizedUsername) {
        User user = retrieveUser(normalizedUsername);
        return removeUser(user.getId());
    }

    /**
     * Removes a user and any studies that have no more users after removal. Studies with no users are deleted
     * completely (including assets and results).
     */
    public List<OwnershipReassignment> removeUser(Long id) {
        return transactions.withTransaction(em -> {
            User user = userDao.findById(id);
            if (user == null) {
                throw new NotFoundException("An user with id \"" + id + "\" doesn't exist.");
            }
            if (user.getUsername().equals(ADMIN_USERNAME)) {
                throw new ForbiddenException("It's not possible to remove user 'admin'.");
            }

            User lockedUser = userDao.findByUsernameAndLock(user.getUsername());
            if (lockedUser == null) throw new NotFoundException("User doesn't exist.");
            return removeLockedUser(lockedUser);
        });
    }

    /**
     * Removes a locked user within the caller's transaction.
     */
    private List<OwnershipReassignment> removeLockedUser(User user) {
        List<OwnershipReassignment> reassignments = new ArrayList<>();
        // Lock and refresh studies in ascending ID order, after the user, before making any changes.
        List<Study> studiesBeforeRemoval = studyDao.findAllByUserWithLock(user);

        // Remove user from all studies and delete studies with no users
        for (Study study : studiesBeforeRemoval) {
            if (!study.getUserList().contains(user)) continue;
            // Only remove study if user is the last member
            if (study.getUserList().size() <= 1) {
                studyService.removeStudyInclAssets(study);
            } else {
                User nextOwner = setNextOwner(study, user);
                if (nextOwner != null) reassignments.add(new OwnershipReassignment(
                        study.getId(), study.getTitle(), nextOwner.getUsername()));
                study.getBatchList().forEach(batch ->
                        batchDao.removeWorkerFromBatch(batch.getId(), user.getWorker().getId()));
                study.removeUser(user);
                studyDao.merge(study);
            }
        }

        // Remove user (cascades delete ApiTokens, LoginAttempts, JatosWorker)
        userDao.remove(user);
        return reassignments;
    }

    public record OwnershipReassignment(Long studyId, String studyTitle, String newOwnerUsername) {}

    private User setNextOwner(Study study, User currentMember) {
        if (study.getOwner().equals(currentMember)) {
            User nextOwner = study.getUserList().stream()
                    .filter(member -> !member.equals(currentMember))
                    .min(Comparator.comparing(User::getUsername))
                    .orElseThrow();
            study.setOwner(nextOwner);
            LOGGER.info("Transferred study " + study.getId() + " ownership to "
                    + nextOwner.getUsername() + " while deleting user " + currentMember.getUsername());
            return nextOwner;
        }
        return null;
    }

    /**
     * Sets the last activity time of the given user
     */
    public void setLastSeen(User user) {
        user.setLastSeen(new Timestamp(new Date().getTime()));
        userDao.merge(user);

    }

    /**
     * Validates the specified properties and adds validation errors, if any, to the given form. This method uses the
     * validate method of the provided properties to obtain a list of validation errors and appends them to the form
     * instance.
     */
    public static <T extends Validatable<List<ValidationError>>> Form<T> validateAndAddErrors(Form<T> form, T props) {
        List<ValidationError> errors = props.validate();
        if (errors == null || errors.isEmpty()) return form;

        for (ValidationError e : errors) {
            form = form.withError(e.key(), e.message());
        }
        return form;
    }

}
