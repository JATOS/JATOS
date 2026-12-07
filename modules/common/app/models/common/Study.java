package models.common;


import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonView;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.base.Strings;
import configuration.common.ConfigurationService;
import jakarta.persistence.*;
import json.common.DefaultJson.JsonForApi;
import json.common.DefaultJson.JsonForPublix;
import utils.common.HashUtils;

import java.sql.Timestamp;
import java.util.*;

import static jakarta.persistence.CascadeType.*;
import static jakarta.persistence.GenerationType.IDENTITY;
import static json.common.DefaultJson.JsonForIO;
import static json.common.DomainJsonMapper.asStringForDB;

/**
 * DB entity of a study. Used for JSON marshalling and JPA persistance.
 *
 * This entity has all properties of a study but not the results of a study. The results of a study are stored in
 * StudyResults and ComponentResult. A study consists of a list components and their model is Component. It can have
 * several Batches.
 *
 * Default values, where necessary, are at the fields or in the constructor.
 *
 * For the GUI a different model (models.gui.StudyProperties) is used.
 */
@Entity
@Table(name = "Study")
public class Study {

    /**
     * Version of this model used for serialisation (e.g. JSON marshaling)
     */
    public static final int SERIAL_VERSION = 3;

    public static final String STUDY = "study";

    /**
     * Possible group session write scopes for a study. SHARED means that every member of a group can modify any field
     * of the group session. MEMBER means that each group member has their own scope within the group session that only
     * they can write to.
     */
    public enum GroupSessionWriteScope {
        SHARED,
        MEMBER
    }

    @Id
    @GeneratedValue(strategy = IDENTITY)
    @JsonView({JsonForPublix.class, JsonForApi.class})
    private Long id;

    /**
     * Universally (world-wide) unique ID. Used for import/export between different JATOS instances. On one JATOS
     * instance it is only allowed to have one study with the same UUID.
     */
    @Column(unique = true, nullable = false)
    @JsonView({JsonForPublix.class, JsonForIO.class, JsonForApi.class})
    private String uuid;

    @JsonView({JsonForPublix.class, JsonForIO.class, JsonForApi.class})
    private String title;

    @Lob
    @JsonView({JsonForPublix.class, JsonForIO.class, JsonForApi.class})
    private String description;

    /**
     * Timestamp of the creation or the last update of this study
     */
    @JsonIgnore
    private Timestamp date;

    /**
     * If a study is locked, it can't be changed.
     */
    @JsonView({JsonForPublix.class, JsonForApi.class})
    private boolean locked = false;

    /**
     * A deactivated study cannot be run by a worker. A study can be deactivated by any admin or by a member user. By
     * default, it's activated (true).
     */
    @JsonView({JsonForApi.class})
    private boolean active = true;

    /**
     * Is this study a group study (e.g. group members can send messages to each other)
     */
    @JsonView({JsonForIO.class, JsonForPublix.class, JsonForApi.class})
    private boolean groupStudy = false;

    /**
     * Group session write scope for this study.
     */
    @Enumerated(EnumType.STRING)
    @JsonView({JsonForIO.class, JsonForPublix.class, JsonForApi.class})
    private GroupSessionWriteScope groupSessionWriteScope = GroupSessionWriteScope.SHARED;

    /**
     * A study with a linear study flow allows the component position to only increase or stay the same (no going back
     * to earlier components).
     */
    @JsonView({JsonForIO.class, JsonForPublix.class, JsonForApi.class})
    private boolean linearStudy = false;

    /**
     * If true a preview of a study run of this study is allowed: the study link can be used many times as long as it
     * does not go further than the first component. As soon as the second component is reached the usual restrictions
     * of the worker apply. 'Single' workers only (PersonalSingleWorker or MultipleSingleWorker).
     */
    @JsonView({JsonForIO.class, JsonForPublix.class, JsonForApi.class})
    private boolean allowPreview = false;

    /**
     * Study assets directory name
     */
    @JsonView({JsonForIO.class, JsonForPublix.class, JsonForApi.class})
    private String dirName;

    /**
     * User comments, reminders, something to share with others. They have no further meaning.
     */
    @Lob
    @JsonView({JsonForIO.class, JsonForApi.class})
    private String comments;

    /**
     * Study input data in JSON format: every study run of this Study gets access to them. Can be used for initial data
     * and configuration. It's called study input in the GUI and can be accessed via 'jatos.studyInput' in jatos.js.
     */
    @Lob
    @JsonView({JsonForPublix.class, JsonForIO.class, JsonForApi.class})
    @JsonAlias({"studyInput", "jsonData"})
    @Column(name = "jsonData")
    private String studyInput;

    /**
     * URL to which should be redirected if the study run finishes. If kept null it won't be redirected and the default
     * endPage will be shown.
     */
    @JsonView({JsonForIO.class, JsonForApi.class})
    private String endRedirectUrl;

    /**
     * Will be shown to the worker on the Study Entry page
     */
    @JsonView({JsonForIO.class, JsonForApi.class})
    private String studyEntryMsg;

    /**
     * List of users that are users of this study (have access rights). The relationship is bidirectional.
     */
    @JsonIgnore
    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(
            name = "StudyUserMap",
            joinColumns = @JoinColumn(name = "study_id", referencedColumnName = "id"),
            inverseJoinColumns = @JoinColumn(name = "user_username", referencedColumnName = "username")
    )
    @SuppressWarnings({"FieldMayBeFinal"})
    private Set<User> userList = new HashSet<>();

    /**
     * Instance-local ownership; never imported or exported with the study properties.
     */
    @JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "owner_username", nullable = false,
            foreignKey = @ForeignKey(name = "FK_study_owner_user"))
    private User owner;

    /**
     * Ordered list of components of this study. The relationship is bidirectional.
     */
    @JsonView({JsonForIO.class})
    @OneToMany(fetch = FetchType.LAZY, cascade = ALL, orphanRemoval = true)
    @OrderColumn(name = "componentList_order")
    @JoinColumn(name = "study_id")
    @SuppressWarnings({"FieldMayBeFinal"})
    private List<Component> componentList = new ArrayList<>();

    /**
     * Ordered list of batches of this study. The relationship is bidirectional.
     */
    @JsonView({JsonForIO.class})
    @OneToMany(fetch = FetchType.LAZY, cascade = {PERSIST, MERGE, REMOVE})
    @OrderColumn(name = "batchList_order")
    @JoinColumn(name = "study_id")
    @SuppressWarnings({"FieldMayBeFinal"})
    private List<Batch> batchList = new ArrayList<>();

    /**
     * Additional configuration stored as JSON in the database, intended for less frequently used settings. Where
     * supported, values are resolved together with global configuration (jatos.conf) and configuration in other
     * entities. May contain encrypted secrets; do not serialize directly.
     */
    @JsonIgnore
    @Lob
    @Column(name = "configuration")
    private String configuration;

    public Study() {
        this.uuid = UUID.randomUUID().toString();
        this.dirName = this.uuid;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getId() {
        return this.id;
    }

    public void setUuid(String uuid) {
        this.uuid = uuid;
    }

    public String getUuid() {
        return this.uuid;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getTitle() {
        return this.title;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getDescription() {
        return this.description;
    }

    @JsonView({JsonForPublix.class, JsonForApi.class})
    public String getDescriptionHash() {
        return !Strings.isNullOrEmpty(getDescription()) ? HashUtils.getHash(getDescription(), HashUtils.SHA_256) : null;
    }

    public void setDirName(String dirName) {
        this.dirName = dirName;
    }

    public String getDirName() {
        return this.dirName;
    }

    public void setComments(String comments) {
        this.comments = comments;
    }

    public String getComments() {
        return this.comments;
    }

    public void setDate(Timestamp timestamp) {
        this.date = timestamp;
    }

    public Timestamp getDate() {
        return this.date;
    }

    public void setLocked(boolean locked) {
        this.locked = locked;
    }

    public boolean isLocked() {
        return this.locked;
    }

    public boolean isActive() {
        return active;
    }

    public void setActive(boolean active) {
        this.active = active;
    }

    public boolean isGroupStudy() {
        return groupStudy;
    }

    public void setGroupStudy(boolean groupStudy) {
        this.groupStudy = groupStudy;
    }

    public GroupSessionWriteScope getGroupSessionWriteScope() {
        return groupSessionWriteScope;
    }

    public void setGroupSessionWriteScope(GroupSessionWriteScope groupSessionWriteScope) {
        this.groupSessionWriteScope = groupSessionWriteScope;
    }

    public boolean isLinearStudy() {
        return linearStudy;
    }

    public void setLinearStudy(boolean linearStudy) {
        this.linearStudy = linearStudy;
    }

    public boolean isAllowPreview() {
        return allowPreview;
    }

    public void setAllowPreview(boolean allowPreview) {
        this.allowPreview = allowPreview;
    }

    public String getStudyInput() {
        return studyInput;
    }

    public void setStudyInput(String studyInput) {
        this.studyInput = asStringForDB(studyInput);
    }

    public String getEndRedirectUrl() {
        return endRedirectUrl;
    }

    public void setEndRedirectUrl(String endRedirectUrl) {
        this.endRedirectUrl = endRedirectUrl;
    }

    public String getStudyEntryMsg() {
        return studyEntryMsg;
    }

    public void setStudyEntryMsg(String studyEntryMsg) {
        this.studyEntryMsg = studyEntryMsg;
    }

    public Set<User> getUserList() {
        return userList;
    }

    /**
     * Adds a user to this study and the study to the user. Because Study is the owning side of the relationship, both
     * updates are handled here to have one source of truth.
     */
    public void addUser(User user) {
        if (user == null) return;
        if (userList.add(user)) {
            user.addStudy(this);
        }
    }

    public void addAllUsers(List<User> userList) {
        userList.forEach(this::addUser);
    }

    /**
     * Removes a user from this study and the study from the user. Because Study is the owning side of the relationship,
     * both updates are handled here to have one source of truth.
     */
    public void removeUser(User user) {
        if (user == null) return;
        if (userList.remove(user)) {
            user.removeStudy(this);
        }
    }

    public void removeAllUsers(List<User> userList) {
        userList.forEach(this::removeUser);
    }

    public User getOwner() {
        return owner;
    }

    public void setOwner(User owner) {
        Objects.requireNonNull(owner, "Study owner must not be null");
        if (this.owner != null) this.owner.getOwnedStudies().remove(this);
        this.owner = owner;
        owner.getOwnedStudies().add(this);
        addUser(owner);
    }

    public List<Component> getComponentList() {
        return this.componentList;
    }

    /**
     * Gets the component of this study at the given position. The smallest position is 1 (and not 0 as in an array).
     */
    public Component getComponent(int position) {
        return componentList.get(position - 1);
    }

    /**
     * Returns the position (index+1) of the component in the list of components of this study or null if it doesn't
     * exist.
     */
    public Integer getComponentPosition(Component component) {
        int index = componentList.indexOf(component);
        return index != -1 ? index + 1 : null;
    }

    public void addComponent(Component component) {
        if (component == null) return;
        if (!componentList.contains(component)) {
            componentList.add(component);
        }
        if (component.getStudy() != this) {
            component.setStudy(this);
        }
    }

    public void removeComponent(Component component) {
        if (component == null) return;
        if (componentList.remove(component) && component.getStudy() == this) {
            component.setStudy(null);
        }
    }

    public boolean hasComponent(Component component) {
        return componentList.contains(component);
    }

    @JsonIgnore
    public Optional<Component> getFirstComponent() {
        if (!componentList.isEmpty()) {
            return Optional.of(componentList.getFirst());
        } else {
            return Optional.empty();
        }
    }

    @JsonIgnore
    public Optional<Component> getLastComponent() {
        if (!componentList.isEmpty()) {
            return Optional.of(componentList.getLast());
        } else {
            return Optional.empty();
        }
    }

    @JsonIgnore
    public Optional<Component> getNextComponent(Component component) {
        int index = componentList.indexOf(component);
        if (index < componentList.size() - 1) {
            return Optional.of(componentList.get(index + 1));
        } else {
            return Optional.empty();
        }
    }

    public List<Batch> getBatchList() {
        return this.batchList;
    }

    /**
     * Adds a batch to this study and the study to the batch. Because Study is the owning side of the relationship, both
     * updates are handled here to have one source of truth.
     */
    public void addBatch(Batch batch) {
        if (batch == null) return;
        if (!batchList.contains(batch)) {
            batchList.add(batch);
        }
        if (batch.getStudy() != this) {
            batch.setStudy(this);
        }
    }

    /**
     * Removes a batch from this study and the study from the batch. Because Study is the owning side of the
     * relationship, both updates are handled here to have one source of truth.
     */
    public void removeBatch(Batch batch) {
        if (batch == null) return;
        if (batchList.remove(batch) && batch.getStudy() == this) {
            batch.setStudy(null);
        }
    }

    @JsonIgnore
    public Batch getDefaultBatch() {
        return this.batchList.getFirst();
    }

    @JsonIgnore
    public ObjectNode getConfiguration() {
        return ConfigurationService.parse(configuration);
    }

    public void setConfiguration(JsonNode value) {
        configuration = value == null ? null : value.toString();
    }

    @JsonIgnore
    public boolean hasConfiguration() {
        return configuration != null;
    }

    /**
     * Returns exportable configuration
     */
    @JsonProperty("config")
    @JsonView(JsonForIO.class)
    public ObjectNode getConfigForExport() {
        return ConfigurationService.forExport(getConfiguration());
    }

    /**
     * Validates and sets imported configuration
     */
    @JsonProperty("config")
    public void setConfigFromImport(JsonNode value) {
        ConfigurationService.validateImport(value);
        setConfiguration(value);
    }

    @Override
    public String toString() {
        return id + " " + title;
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof Study other)) return false;
        return getId() != null && getId().equals(other.getId());
    }

}
