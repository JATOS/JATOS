package services.gui.importexport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.base.Strings;
import configuration.common.ConfigurationService;
import configuration.common.GitCredentials;
import configuration.common.StudyConnectionsAccessor;
import configuration.common.UserGitCredentialsAccessor;
import exceptions.common.BadRequestException;
import exceptions.common.FieldValidationException;
import general.common.Common;
import http.common.HttpUtils;
import models.common.Study;
import models.common.User;
import org.eclipse.jgit.transport.CredentialItem;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.URIish;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import utils.common.GitCredentialsEncryption;

import javax.inject.Inject;
import javax.inject.Singleton;

import static configuration.common.GitCredentials.SECRET;
import static general.common.ApiEnvelope.ErrorCode.CONFIG_ERROR;

/**
 * Selects one credentials before accessing Git. Callers authorize access and supply managed owners in a transaction. A
 * failed authentication never falls back to another credentials. Only the configured HTTPS origin receives it.
 * Credentials can be stored in the database for a study connection or a user, with encrypted secrets, or supplied
 * globally through jatos.conf. Selection order is study credentials, matching owner credentials, matching global
 * credentials, then anonymous access. Explicit anonymous access overrides all configured credentials.
 */
@Singleton
public class GitCredentialsResolver {

    private final GitCredentialsEncryption encryption;

    @Inject
    public GitCredentialsResolver(GitCredentialsEncryption encryption) {
        this.encryption = encryption;
    }

    /**
     * Selects credentials for a new study from validated study connection settings and its future owner.
     */
    public ResolvedCredentials forStudyCreation(JsonNode git, User owner) {
        StudyConnectionsService.validateGitForCreation(git);
        Study overrides = new Study();
        var config = overrides.getConfiguration();
        new StudyConnectionsAccessor(config).setAnonymous(git.path("anonymous").asBoolean());
        overrides.setConfiguration(config);
        String origin = HttpUtils.getGitOriginFromRepositoryUrl(git.path("url").asText());
        var credentials = git.path("credentials");
        if (credentials.isObject()) {
            if (credentials.path(SECRET).asText().isEmpty())
                throw new FieldValidationException("git.credentials.secret", "Provide a secret for new credentials.");
            if (credentials.path("username").asText().contains(":"))
                throw new FieldValidationException("git.credentials.username", "Git usernames cannot contain colons.");
        }
        ObjectNode configuration = ConfigurationService.effective(overrides);
        ResolvedCredentials resolved;
        if (new StudyConnectionsAccessor(overrides.getConfiguration()).isAnonymous()) {
            resolved = resolveAnonymousCredentials(origin);
        } else if (credentials.isObject()) {
            resolved = new ResolvedCredentials(origin, "study", credentials.path("username").asText(), credentials.path(SECRET).asText());
        } else {
            resolved = resolveOwnerOrGlobalCredentials(origin, owner);
        }
        resolved.configuration = configuration;
        return resolved;
    }

    /**
     * Selects credentials for an existing study, honoring its anonymous override and stored credentials.
     */
    public ResolvedCredentials forExistingStudy(Study study) {
        ObjectNode configuration = ConfigurationService.effective(study);
        ResolvedCredentials resolved = selectForStudy(study);
        resolved.configuration = configuration;
        return resolved;
    }

    private ResolvedCredentials selectForStudy(Study study) {
        var studyConnections = new StudyConnectionsAccessor(study.getConfiguration());
        String origin = HttpUtils.getGitOriginFromRepositoryUrl(studyConnections.getGitUrl());
        if (studyConnections.isAnonymous()) {
            return resolveAnonymousCredentials(origin);
        }
        if (studyConnections.getGitCredentials() != null) {
            return resolveStoredCredentials(origin, "study", studyConnections.getGitCredentials(), "study:" + study.getId());
        }
        return resolveOwnerOrGlobalCredentials(origin, study.getOwner());
    }

    /**
     * Uses matching owner credentials, otherwise considers global credentials.
     */
    private ResolvedCredentials resolveOwnerOrGlobalCredentials(String origin, User owner) {
        GitCredentials credentials = new UserGitCredentialsAccessor(owner.getConfiguration()).get();
        if (credentials != null && origin.equals(credentials.origin())) {
            return resolveStoredCredentials(origin, "owner", credentials, "user:" + owner.getUsername());
        }
        return resolveGlobalOrAnonymousCredentials(origin);
    }

    /**
     * Validates global settings and uses their credentials for a matching origin, otherwise returns anonymous access.
     */
    private ResolvedCredentials resolveGlobalOrAnonymousCredentials(String origin) {
        String configuredOrigin = Common.getStudyConnectionsGitCredentialsOrigin();
        String username = Common.getStudyConnectionsGitCredentialsUsername();
        String secret = Common.getStudyConnectionsGitCredentialsSecret();
        if (Strings.isNullOrEmpty(configuredOrigin) && Strings.isNullOrEmpty(username) && Strings.isNullOrEmpty(secret))
            return resolveAnonymousCredentials(origin);
        String normalizedOrigin;
        try {
            normalizedOrigin = HttpUtils.normalizeGitOrigin(configuredOrigin);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Global Git credentials require a valid HTTPS origin without a repository path.", CONFIG_ERROR);
        }
        if (!GitCredentials.validUsername(username) || Strings.isNullOrEmpty(secret))
            throw new BadRequestException("Global Git credentials require a valid username and password/token.", CONFIG_ERROR);
        if (origin.equals(normalizedOrigin)) return new ResolvedCredentials(origin, "global", username, secret);
        return resolveAnonymousCredentials(origin);
    }

    /**
     * Reports the saved connection's credential source without decrypting secrets or testing authentication.
     */
    public String credentialSource(Study study) {
        var connection = new StudyConnectionsAccessor(study.getConfiguration());
        String repositoryUrl = connection.getGitUrl();
        if (repositoryUrl == null) return "none";
        if (repositoryUrl.length() > 2048) return "invalid_url";
        final String origin;
        try {
            origin = HttpUtils.getGitOriginFromRepositoryUrl(repositoryUrl);
        } catch (IllegalArgumentException e) {
            return "invalid_url";
        }
        if (connection.isAnonymous()) return "anonymous";
        GitCredentials studyCredentials = connection.getGitCredentials();
        if (studyCredentials != null)
            return origin.equals(studyCredentials.origin()) ? "study" : "invalid_credentials";
        GitCredentials credentials = new UserGitCredentialsAccessor(study.getOwner().getConfiguration()).get();
        if (credentials != null && origin.equals(credentials.origin())) return "owner";
        try (var resolved = resolveGlobalOrAnonymousCredentials(origin)) {
            return resolved.source();
        } catch (BadRequestException e) {
            return "invalid_global";
        }
    }

    /**
     * Checks the stored credentials origin and decrypts its secret; failures never trigger a fallback.
     */
    private ResolvedCredentials resolveStoredCredentials(String origin, String source, GitCredentials credentials, String owner) {
        if (!origin.equals(credentials.origin()))
            throw new BadRequestException("The stored Git credentials origin does not match the repository. Replace or remove it.");
        try {
            String decryptedSecret = encryption.decrypt(credentials.encryptedSecret(), GitCredentialsService.encryptionContext(owner, credentials));
            return new ResolvedCredentials(origin, source, credentials.username(), decryptedSecret);
        } catch (IllegalStateException e) {
            throw new BadRequestException("Stored Git credentials cannot be decrypted. Enter the password or token again.");
        }
    }

    /**
     * Creates a provider that supplies no credentials.
     */
    private static ResolvedCredentials resolveAnonymousCredentials(String origin) {
        return new ResolvedCredentials(origin, "anonymous", null, null);
    }

    /**
     * Catalog entries must never select study, owner or installation credentials.
     */
    public static ResolvedCredentials resolveForCatalog(String origin) {
        ResolvedCredentials credentials = resolveAnonymousCredentials(origin);
        credentials.configuration = ConfigurationService.effective(null);
        return credentials;
    }

    /**
     * Noninteractive, origin-bound provider. Deliberately not a DTO; never return it in an API response.
     */
    public static final class ResolvedCredentials extends CredentialsProvider implements AutoCloseable {

        private ObjectNode configuration;

        public int timeout() {
            return configuration.path("timeout").path("value").asInt();
        }

        public String identityName() {
            return configuration.path("name").path("value").asText();
        }

        public String identityEmail() {
            return configuration.path("email").path("value").asText();
        }

        public boolean useUserDetails() {
            return configuration.path("useUserDetails").path("value").asBoolean();
        }

        private final String origin;
        private final String source;
        private final UsernamePasswordCredentialsProvider delegate;

        /**
         * Binds credentials to one origin or creates anonymous access when the secret is absent.
         */
        private ResolvedCredentials(String origin, String source, String username, String secret) {
            this.origin = origin;
            this.source = source;
            delegate = secret == null ? null : new UsernamePasswordCredentialsProvider(username, secret);
        }

        /**
         * Returns the credentials source label for feedback, without revealing credentials.
         */
        public String source() {
            return source;
        }

        /**
         * Prevents JGit from prompting for credentials during server requests.
         */
        @Override
        public boolean isInteractive() {
            return false;
        }

        /**
         * Reports whether the selected provider can supply the requested credentials items.
         */
        @Override
        public boolean supports(CredentialItem... items) {
            return delegate != null && delegate.supports(items);
        }

        /**
         * Supplies credentials only for HTTPS requests to the configured origin.
         */
        @Override
        public boolean get(URIish uri, CredentialItem... items) {
            if (delegate == null) return false;
            try {
                if (!origin.equals(HttpUtils.getGitOriginFromRepositoryUrl(uri.toString()))) return false;
            } catch (IllegalArgumentException e) {return false;}
            return delegate.get(uri, items);
        }

        /**
         * Clears the password held by the delegated credentials provider.
         */
        @Override
        public void close() {
            if (delegate != null) delegate.clear();
        }
    }
}
