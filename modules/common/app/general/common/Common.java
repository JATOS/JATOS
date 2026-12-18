package general.common;

import com.google.common.base.Strings;
import com.typesafe.config.Config;
import com.typesafe.config.ConfigFactory;
import com.typesafe.config.ConfigValueType;
import http.common.HttpUtils;
import org.apache.commons.lang3.tuple.Pair;
import play.Logger;
import play.Logger.ALogger;
import play.mvc.Http;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * This class provides configuration properties that are common to all modules of JATOS. It mostly takes parameters from
 * application.conf. It is initialized during JATOS start (triggered in GuiceConfig). Since most fields are initialized
 * by the constructor during the JATOS' start (triggered in GuiceConfig), it's safe to access them via static getter
 * methods.
 */
@Singleton
public class Common {

    private static final ALogger LOGGER = Logger.of(Common.class);

    private static String jatosVersion;
    private static final String jatosApiVersion = "1.1.0";
    private static String applicationSecret;
    private static boolean isServer;
    private static String basepath;
    private static String studyAssetsRootPath;
    private static boolean studyLogsEnabled;
    private static String studyLogsPath;
    private static boolean resultUploadsEnabled;
    private static String resultUploadsPath;
    private static long resultUploadsMaxFileSize;
    private static long resultUploadsLimitPerStudyRun;
    private static long resultDataMaxSize;
    private static long httpMaxMemoryBuffer;
    private static long studyArchiveMaxSize;
    private static int studyArchiveMaxEntries;
    private static long studyArchiveMaxPropertiesSize;
    private static long studyArchiveMaxMemoryBuffer;
    private static long studyAssetsMaxFileSize;
    private static int maxResultsDbQuerySize;
    private static Duration userSessionTimeout;
    private static Duration userSessionInactivity;
    private static boolean userSessionAllowKeepSignedin;
    private static String dbUrl;
    private static String dbDriver;
    private static String dbConnectionPoolSize;
    private static String mac;
    private static int userPasswordLength;
    private static int userPasswordStrength;
    private static String userAdminPassword;
    private static String jatosUrlBasePath;
    private static String jatosUpdateMsg;
    private static String jatosHttpAddress;
    private static int jatosHttpPort;
    private static String ldapUrl;
    private static String ldapUserAttribute;
    private static List<String> ldapBaseDn;
    private static String ldapAdminDn;
    private static String ldapAdminPassword;
    private static Duration ldapTimeout;
    private static String oauthGoogleClientId;
    private static String oidcDiscoveryUrl;
    private static String oidcClientId;
    private static String oidcClientSecret;
    private static String oidcPkceMode;
    private static List<String> oidcScope;
    private static String oidcUsernameFrom;
    private static boolean oidcAllowUnverifiedEmail;
    private static String oidcIdTokenSigningAlgorithm;
    private static String oidcSigninButtonText;
    private static String oidcSigninButtonLogoUrl;
    private static String oidcSuccessFeedback;
    private static String orcidDiscoveryUrl;
    private static String orcidClientId;
    private static String orcidClientSecret;
    private static String orcidPkceMode;
    private static List<String> orcidScope;
    private static String orcidUsernameFrom;
    private static boolean orcidAllowUnverifiedEmail;
    private static String orcidIdTokenSigningAlgorithm;
    private static String orcidSigninButtonText;
    private static String orcidSigninButtonLogoUrl;
    private static String orcidSuccessFeedback;
    private static String sramDiscoveryUrl;
    private static String sramClientId;
    private static String sramClientSecret;
    private static String sramPkceMode;
    private static List<String> sramScope;
    private static String sramUsernameFrom;
    private static boolean sramAllowUnverifiedEmail;
    private static String sramIdTokenSigningAlgorithm;
    private static String sramSigninButtonText;
    private static String sramSigninButtonLogoUrl;
    private static String sramSuccessFeedback;
    private static String conextDiscoveryUrl;
    private static String conextClientId;
    private static String conextClientSecret;
    private static String conextPkceMode;
    private static List<String> conextScope;
    private static String conextUsernameFrom;
    private static boolean conextAllowUnverifiedEmail;
    private static String conextIdTokenSigningAlgorithm;
    private static String conextSigninButtonText;
    private static String conextSigninButtonLogoUrl;
    private static String conextSuccessFeedback;
    private static String termsOfUseUrl;
    private static String brandingUrl;
    private static String locale;
    private static boolean studyOwnerAllowedToAddAllUsers;
    private static boolean idCookiesSecure;
    private static Http.Cookie.SameSite idCookiesSameSite;
    private static int idCookiesLimit;
    private static boolean showStudyAssetsSizeInStudyManager;
    private static boolean showResultDataSizeInStudyManager;
    private static boolean showResultFileSizeInStudyManager;
    private static boolean userRoleAllowSuperuser;
    private static boolean jatosMcpEnabled;
    private static List<String> jatosMcpAllowedOrigins;
    private static Duration jatosMcpApiTimeout;
    private static long jatosMcpMaxResponseSize;
    private static long jatosMcpMaxRequestSize;
    private static boolean jatosApiAllowed;
    private static boolean jatosApiTokensApiGenerationAllowed;
    private static Duration jatosApiTokensApiGenerationExpiresAfter;
    private static String logsPath;
    private static String logsFilename;
    private static String logsAppender;
    private static List<String> logsRequestCategories;
    private static String tmpPath;
    private static boolean multiNode;
    private static Duration groupMessageAckTimeout;
    private static String threadPoolSize;
    private static String studyAssetsThreadPoolSize;
    private static String studyArchiveSuffix;
    private static String resultsArchiveSuffix;
    private static boolean groupsCleaningAllowed;
    private static Duration groupsCleaningInterval;
    private static Duration groupsCleaningMemberIdleAfter;
    private static Duration lastSeenDateUpdateThreshold;
    private static boolean openaiCompatibleProxyAllowed;
    private static String openaiCompatibleProxyServerUrl;
    private static String openaiCompatibleProxyApiKey;
    private static List<String> openaiCompatibleProxyAllowedPaths;
    private static int openaiCompatibleProxyCallLimit;
    private static Duration openaiCompatibleProxyTimeout;
    private static boolean geminiProxyAllowed;
    private static String geminiProxyApiKey;
    private static List<String> geminiProxyAllowedPaths;
    private static int geminiProxyCallLimit;
    private static Duration geminiProxyTimeout;
    private static boolean mistralProxyAllowed;
    private static String mistralProxyApiKey;
    private static List<String> mistralProxyAllowedPaths;
    private static int mistralProxyCallLimit;
    private static Duration mistralProxyTimeout;
    private static boolean anthropicProxyAllowed;
    private static String anthropicProxyApiKey;
    private static List<String> anthropicProxyAllowedPaths;
    private static int anthropicProxyCallLimit;
    private static Duration anthropicProxyTimeout;
    private static String anthropicProxyApiVersion;
    private static String anthropicProxyWorkspaceId;
    private static boolean openAiProxyAllowed;
    private static String openAiProxyApiKey;
    private static String openAiProxyOrganizationId;
    private static String openAiProxyProjectId;
    private static List<String> openAiProxyAllowedPaths;
    private static int openAiProxyCallLimit;
    private static Duration openAiProxyTimeout;
    private static List<String> studyConnectionsLocalFolderAllowedRoots;
    private static Duration studyConnectionsGitTimeout;
    private static String studyConnectionsGitCredentialsOrigin;
    private static String studyConnectionsGitCredentialsUsername;
    private static String studyConnectionsGitCredentialsSecret;
    private static String studyConnectionsGitIdentityName;
    private static String studyConnectionsGitIdentityEmail;
    private static boolean studyConnectionsGitIdentityUseUserDetails;
    private static boolean studyCatalogEnabled;
    private static String studyCatalogUrl;
    private static Duration studyCatalogCacheDuration;
    private static long studyCatalogMaxFeedSize;
    private static long studyCatalogMaxDownloadSize;
    private static Duration studyCatalogDownloadTimeout;
    private static List<String> studyCatalogAllowedPrivateHosts;

    /**
     * List of regular expressions and their description as Pairs that define password restrictions (the regexes are
     * from https://stackoverflow.com/questions/19605150)
     */
    private static final List<Pair<String, String>> userPasswordStrengthRegexList = Arrays.asList(
            Pair.of("The password has no further restrictions on the type of characters.", "^.*$"),
            Pair.of("The password must have at least one Latin letter and one number.",
                    "^(?=.*?[A-Za-z])(?=.*?[0-9]).{2,}$"),
            Pair.of("The password must have at least one Latin letter, one number and one special character (#?!@$%^&*-).",
                    "^(?=.*?[A-Za-z])(?=.*?[0-9])(?=.*?[#?!@$%^&*-]).{3,}$"),
            Pair.of("The password must have at least one uppercase Latin letter, one lowercase Latin letter, one number and one special character (#?!@$%^&*-).",
                    "^(?=.*?[a-z])(?=.*?[A-Z])(?=.*?[0-9])(?=.*?[#?!@$%^&*-]).{4,}"));

    @Inject
    Common(Config config) {
        jatosVersion = BuildInfo.version();
        isServer = config.getBoolean("jatos.isServer");
        applicationSecret = config.hasPath("play.http.secret.key") ? config.getString("play.http.secret.key") : null;
        basepath = config.getString("play.server.dir");
        studyAssetsRootPath = obtainPath(config, config.hasPath("jatos.studyAssets.rootPath")
                ? "jatos.studyAssets.rootPath" : "jatos.studyAssetsRootPath");
        studyAssetsMaxFileSize = config.getBytes("jatos.studyAssets.maxFileSize");
        LOGGER.info("Path to study assets directory is " + studyAssetsRootPath);
        studyLogsEnabled = config.getBoolean("jatos.studyLogs.enabled");
        studyLogsPath = obtainPath(config, "jatos.studyLogs.path");
        LOGGER.info("Path to study logs directory is " + studyLogsPath);
        resultUploadsEnabled = config.getBoolean("jatos.resultUploads.enabled");
        resultUploadsPath = obtainPath(config, "jatos.resultUploads.path");
        LOGGER.info("Path to uploads directory is " + resultUploadsPath);
        resultUploadsMaxFileSize = config.getBytes("jatos.resultUploads.maxFileSize");
        resultUploadsLimitPerStudyRun = config.getBytes("jatos.resultUploads.limitPerStudyRun");
        resultDataMaxSize = config.getBytes("jatos.resultData.maxSize");
        httpMaxMemoryBuffer = config.getBytes("jatos.http.parser.maxMemoryBuffer");
        studyArchiveMaxSize = config.getBytes("jatos.studyArchive.maxSize");
        studyArchiveMaxEntries = config.getInt("jatos.studyArchive.maxEntries");
        studyArchiveMaxPropertiesSize = config.getBytes("jatos.studyArchive.maxPropertiesSize");
        studyArchiveMaxMemoryBuffer = config.getBytes("jatos.studyArchive.maxMemoryBuffer");
        maxResultsDbQuerySize = config.getInt("jatos.maxResultsDbQuerySize");
        userSessionTimeout = getDurationWithDefaultUnit(config, "jatos.userSession.timeout", ChronoUnit.MINUTES);
        userSessionInactivity = getDurationWithDefaultUnit(config, "jatos.userSession.inactivity", ChronoUnit.MINUTES);
        userSessionAllowKeepSignedin = config.getBoolean("jatos.userSession.allowKeepSignedin");
        dbUrl = config.getString("db.default.url"); // Also jatos.db.url
        dbDriver = config.getString("db.default.driver"); // Also jatos.db.driver
        dbConnectionPoolSize = config.getString("jatos.db.connectionPool.size");
        mac = fillMac();
        userPasswordLength = config.getInt("jatos.user.password.length");
        userPasswordStrength = config.getInt("jatos.user.password.strength");
        if (userPasswordStrength > userPasswordStrengthRegexList.size()) {
            userPasswordStrength = 0;
        }
        userAdminPassword = !config.getIsNull("jatos.user.admin.password")
                ? config.getString("jatos.user.admin.password")
                : null;
        jatosUrlBasePath = config.getString("play.http.context"); // Also jatos.urlBasePath
        jatosUpdateMsg = !config.getIsNull("jatos.update.msg") ? config.getString("jatos.update.msg") : null;
        jatosHttpAddress = config.getString("play.server.http.address"); // Also jatos.http.address
        jatosHttpPort = config.getInt("play.server.http.port"); // Also jatos.http.port
        ldapUrl = config.getString("jatos.user.authentication.ldap.url");
        ldapUserAttribute = config.getString("jatos.user.authentication.ldap.userAttribute");
        if (config.getValue("jatos.user.authentication.ldap.basedn").valueType() == ConfigValueType.STRING) {
            String baseDn = config.getString("jatos.user.authentication.ldap.basedn");
            ldapBaseDn = baseDn.stripLeading().startsWith("[")
                    ? getStringList(config, "jatos.user.authentication.ldap.basedn")
                    : Collections.singletonList(baseDn);
        } else if (config.getValue("jatos.user.authentication.ldap.basedn").valueType() == ConfigValueType.LIST) {
            ldapBaseDn = config.getStringList("jatos.user.authentication.ldap.basedn");
        }
        ldapAdminDn = config.getString("jatos.user.authentication.ldap.admin.dn");
        ldapAdminPassword = config.getString("jatos.user.authentication.ldap.admin.password");
        ldapTimeout = getDurationWithDefaultUnit(config, "jatos.user.authentication.ldap.timeout", ChronoUnit.MILLIS);
        oauthGoogleClientId = config.getString("jatos.user.authentication.oauth.googleClientId");
        oidcDiscoveryUrl = config.getString("jatos.user.authentication.oidc.discoveryUrl");
        oidcClientId = config.getString("jatos.user.authentication.oidc.clientId");
        oidcClientSecret = config.getString("jatos.user.authentication.oidc.clientSecret");
        oidcPkceMode = readPkceMode(config, "jatos.user.authentication.oidc.pkceMode");
        oidcScope = getStringList(config, "jatos.user.authentication.oidc.scope");
        oidcUsernameFrom = config.getString("jatos.user.authentication.oidc.usernameFrom");
        oidcAllowUnverifiedEmail = config.getBoolean("jatos.user.authentication.oidc.allowUnverifiedEmail");
        oidcIdTokenSigningAlgorithm = config.getString("jatos.user.authentication.oidc.idTokenSigningAlgorithm");
        oidcSigninButtonText = config.getString("jatos.user.authentication.oidc.signInButtonText");
        oidcSigninButtonLogoUrl = config.getString("jatos.user.authentication.oidc.signInButtonLogoUrl");
        oidcSuccessFeedback = config.getString("jatos.user.authentication.oidc.successFeedback");
        orcidDiscoveryUrl = config.getString("jatos.user.authentication.orcid.discoveryUrl");
        orcidClientId = config.getString("jatos.user.authentication.orcid.clientId");
        orcidClientSecret = config.getString("jatos.user.authentication.orcid.clientSecret");
        orcidPkceMode = readPkceMode(config, "jatos.user.authentication.orcid.pkceMode");
        orcidScope = getStringList(config, "jatos.user.authentication.orcid.scope");
        orcidUsernameFrom = config.getString("jatos.user.authentication.orcid.usernameFrom");
        orcidAllowUnverifiedEmail = config.getBoolean("jatos.user.authentication.orcid.allowUnverifiedEmail");
        orcidIdTokenSigningAlgorithm = config.getString("jatos.user.authentication.orcid.idTokenSigningAlgorithm");
        orcidSigninButtonText = config.getString("jatos.user.authentication.orcid.signInButtonText");
        orcidSigninButtonLogoUrl = config.getString("jatos.user.authentication.orcid.signInButtonLogoUrl");
        orcidSuccessFeedback = config.getString("jatos.user.authentication.orcid.successFeedback");
        sramDiscoveryUrl = config.getString("jatos.user.authentication.sram.discoveryUrl");
        sramClientId = config.getString("jatos.user.authentication.sram.clientId");
        sramClientSecret = config.getString("jatos.user.authentication.sram.clientSecret");
        sramPkceMode = readPkceMode(config, "jatos.user.authentication.sram.pkceMode");
        sramScope = getStringList(config, "jatos.user.authentication.sram.scope");
        sramUsernameFrom = config.getString("jatos.user.authentication.sram.usernameFrom");
        sramAllowUnverifiedEmail = config.getBoolean("jatos.user.authentication.sram.allowUnverifiedEmail");
        sramIdTokenSigningAlgorithm = config.getString("jatos.user.authentication.sram.idTokenSigningAlgorithm");
        sramSigninButtonText = config.getString("jatos.user.authentication.sram.signInButtonText");
        sramSigninButtonLogoUrl = config.getString("jatos.user.authentication.sram.signInButtonLogoUrl");
        sramSuccessFeedback = config.getString("jatos.user.authentication.sram.successFeedback");
        conextDiscoveryUrl = config.getString("jatos.user.authentication.conext.discoveryUrl");
        conextClientId = config.getString("jatos.user.authentication.conext.clientId");
        conextClientSecret = config.getString("jatos.user.authentication.conext.clientSecret");
        conextPkceMode = readPkceMode(config, "jatos.user.authentication.conext.pkceMode");
        conextScope = getStringList(config, "jatos.user.authentication.conext.scope");
        conextUsernameFrom = config.getString("jatos.user.authentication.conext.usernameFrom");
        conextAllowUnverifiedEmail = config.getBoolean("jatos.user.authentication.conext.allowUnverifiedEmail");
        conextIdTokenSigningAlgorithm = config.getString("jatos.user.authentication.conext.idTokenSigningAlgorithm");
        conextSigninButtonText = config.getString("jatos.user.authentication.conext.signInButtonText");
        conextSigninButtonLogoUrl = config.getString("jatos.user.authentication.conext.signInButtonLogoUrl");
        conextSuccessFeedback = config.getString("jatos.user.authentication.conext.successFeedback");
        termsOfUseUrl = config.getString("jatos.termsOfUseUrl");
        brandingUrl = config.getString("jatos.brandingUrl");
        locale = config.getString("jatos.locale");
        studyOwnerAllowedToAddAllUsers = config.getBoolean("jatos.studyOwner.allowAddAllUsers");
        idCookiesSecure = config.getBoolean("jatos.idCookies.secure");
        idCookiesSameSite = fillIdCookiesSameSite(config);
        idCookiesLimit = config.getInt("jatos.idCookies.limit");
        showStudyAssetsSizeInStudyManager = config.getBoolean("jatos.studyAdmin.showStudyAssetsSize");
        showResultDataSizeInStudyManager = config.getBoolean("jatos.studyAdmin.showResultDataSize");
        showResultFileSizeInStudyManager = config.getBoolean("jatos.studyAdmin.showResultFileSize");
        userRoleAllowSuperuser = config.getBoolean("jatos.user.role.allowSuperuser");
        jatosMcpEnabled = config.getBoolean("jatos.mcp.enabled");
        jatosMcpAllowedOrigins = List.copyOf(getStringList(config, "jatos.mcp.allowedOrigins"));
        jatosMcpApiTimeout = config.getDuration("jatos.mcp.apiTimeout");
        jatosMcpMaxResponseSize = config.getBytes("jatos.mcp.maxResponseSize");
        jatosMcpMaxRequestSize = config.getBytes("jatos.mcp.maxRequestSize");
        jatosApiAllowed = config.getBoolean("jatos.api.allowed");
        jatosApiTokensApiGenerationAllowed = config.getBoolean("jatos.api.tokens.apiGeneration.allowed");
        jatosApiTokensApiGenerationExpiresAfter = getDurationWithDefaultUnit(config, "jatos.api.tokens.apiGeneration.expiresAfter", ChronoUnit.SECONDS);
        logsPath = obtainPath(config, "jatos.logs.path");
        LOGGER.info("Path to logs directory is " + logsPath);
        logsFilename = config.getString("jatos.logs.filename");
        logsAppender = config.getString("jatos.logs.appender");
        logsRequestCategories = getStringList(config, "jatos.logs.requestCategories");
        multiNode = config.getBoolean("jatos.multiNode");
        groupMessageAckTimeout = getDurationWithDefaultUnit(config, "jatos.groupMessageAckTimeout", ChronoUnit.SECONDS);
        tmpPath = config.getIsNull("jatos.tmpPath")
                ? Path.of(System.getProperty("java.io.tmpdir"), "jatos").toString()
                : obtainPath(config, "jatos.tmpPath");
        LOGGER.info("Path to tmp directory is " + tmpPath);
        threadPoolSize = config.getString("jatos.threadPool.size");
        studyAssetsThreadPoolSize = config.getString("jatos.studyAssets.threadPool.size");
        studyArchiveSuffix = config.getString("jatos.studyArchive.suffix");
        resultsArchiveSuffix = config.getString("jatos.resultsArchive.suffix");
        groupsCleaningAllowed = config.getBoolean("jatos.groups.cleaning.allowed");
        groupsCleaningInterval = getDurationWithDefaultUnit(config, "jatos.groups.cleaning.interval", ChronoUnit.SECONDS);
        groupsCleaningMemberIdleAfter = getDurationWithDefaultUnit(config, "jatos.groups.cleaning.memberIdleAfter", ChronoUnit.SECONDS);
        lastSeenDateUpdateThreshold = getDurationWithDefaultUnit(config, "jatos.studyResult.lastSeenDate.updateThreshold", ChronoUnit.SECONDS);
        openaiCompatibleProxyApiKey = config.getString("jatos.ai.openaiCompatible.proxy.apiKey");
        openaiCompatibleProxyAllowed = config.getBoolean("jatos.ai.openaiCompatible.proxy.allowed");
        openaiCompatibleProxyServerUrl = readOpenAiCompatibleServerUrl(config, "jatos.ai.openaiCompatible.proxy.serverUrl");
        openaiCompatibleProxyAllowedPaths = getStringList(config, "jatos.ai.openaiCompatible.proxy.allowedPaths");
        openaiCompatibleProxyCallLimit = config.getInt("jatos.ai.openaiCompatible.proxy.callLimit");
        openaiCompatibleProxyTimeout = getDurationWithDefaultUnit(config, "jatos.ai.openaiCompatible.proxy.timeout", ChronoUnit.SECONDS);
        geminiProxyAllowed = config.getBoolean("jatos.ai.gemini.proxy.allowed");
        geminiProxyApiKey = config.getString("jatos.ai.gemini.proxy.apiKey");
        geminiProxyAllowedPaths = getStringList(config, "jatos.ai.gemini.proxy.allowedPaths");
        geminiProxyCallLimit = config.getInt("jatos.ai.gemini.proxy.callLimit");
        geminiProxyTimeout = getDurationWithDefaultUnit(config, "jatos.ai.gemini.proxy.timeout", ChronoUnit.SECONDS);
        mistralProxyAllowed = config.getBoolean("jatos.ai.mistral.proxy.allowed");
        mistralProxyApiKey = config.getString("jatos.ai.mistral.proxy.apiKey");
        mistralProxyAllowedPaths = getStringList(config, "jatos.ai.mistral.proxy.allowedPaths");
        mistralProxyCallLimit = config.getInt("jatos.ai.mistral.proxy.callLimit");
        mistralProxyTimeout = getDurationWithDefaultUnit(config, "jatos.ai.mistral.proxy.timeout", ChronoUnit.SECONDS);
        anthropicProxyAllowed = config.getBoolean("jatos.ai.anthropic.proxy.allowed");
        anthropicProxyApiKey = config.getString("jatos.ai.anthropic.proxy.apiKey");
        anthropicProxyAllowedPaths = getStringList(config, "jatos.ai.anthropic.proxy.allowedPaths");
        anthropicProxyCallLimit = config.getInt("jatos.ai.anthropic.proxy.callLimit");
        anthropicProxyTimeout = getDurationWithDefaultUnit(config, "jatos.ai.anthropic.proxy.timeout", ChronoUnit.SECONDS);
        anthropicProxyApiVersion = config.getString("jatos.ai.anthropic.proxy.apiVersion");
        anthropicProxyWorkspaceId = config.getString("jatos.ai.anthropic.proxy.workspaceId");
        openAiProxyOrganizationId = config.getString("jatos.ai.openai.proxy.organizationId");
        openAiProxyProjectId = config.getString("jatos.ai.openai.proxy.projectId");
        openAiProxyAllowed = config.getBoolean("jatos.ai.openai.proxy.allowed");
        openAiProxyApiKey = config.getString("jatos.ai.openai.proxy.apiKey");
        openAiProxyAllowedPaths = getStringList(config, "jatos.ai.openai.proxy.allowedPaths");
        openAiProxyCallLimit = config.getInt("jatos.ai.openai.proxy.callLimit");
        openAiProxyTimeout = getDurationWithDefaultUnit(config, "jatos.ai.openai.proxy.timeout", ChronoUnit.SECONDS);
        studyConnectionsLocalFolderAllowedRoots = getStringList(config, "jatos.studyConnections.localFolder.allowedRoots");
        studyConnectionsGitTimeout = getDurationWithDefaultUnit(config, "jatos.studyConnections.git.timeout", ChronoUnit.SECONDS);
        studyConnectionsGitCredentialsOrigin = config.getString("jatos.studyConnections.git.credentials.origin");
        studyConnectionsGitCredentialsUsername = config.getString("jatos.studyConnections.git.credentials.username");
        studyConnectionsGitCredentialsSecret = config.getString("jatos.studyConnections.git.credentials.secret");
        studyConnectionsGitIdentityName = config.getString("jatos.studyConnections.git.identity.name");
        studyConnectionsGitIdentityEmail = config.getString("jatos.studyConnections.git.identity.email");
        studyConnectionsGitIdentityUseUserDetails = config.getBoolean("jatos.studyConnections.git.identity.useUserDetails");
        studyCatalogEnabled = config.getBoolean("jatos.studyCatalog.enabled");
        studyCatalogUrl = config.getString("jatos.studyCatalog.url");
        studyCatalogCacheDuration = config.getDuration("jatos.studyCatalog.cacheDuration");
        studyCatalogMaxFeedSize = config.getBytes("jatos.studyCatalog.maxFeedSize");
        studyCatalogMaxDownloadSize = config.getBytes("jatos.studyCatalog.maxDownloadSize");
        studyCatalogDownloadTimeout = config.getDuration("jatos.studyCatalog.downloadTimeout");
        studyCatalogAllowedPrivateHosts = List.copyOf(getStringList(config, "jatos.studyCatalog.allowedPrivateHosts"));
    }

    /**
     * Reads native config lists or array strings supplied through environment variables.
     */
    private static List<String> getStringList(Config config, String path) {
        if (config.getValue(path).valueType() == ConfigValueType.STRING) {
            return ConfigFactory.parseString("value = " + config.getString(path)).getStringList("value");
        }
        return config.getStringList(path);
    }

    /**
     * Resolves a configured filesystem path into an absolute, canonical path usable by the runtime. The returned path
     * is always absolute and normalized for the host operating system.
     */
    private String obtainPath(Config config, String property) {
        String pathStr = config.getString(property);
        // Replace ~ with actual home directory
        pathStr = pathStr.replace("~", System.getProperty("user.home"));
        // Replace Unix-like file separator with the actual system's one
        Path path = Path.of(pathStr);
        // If it is a relative path, add JATOS' base path as a prefix
        if (!(path.isAbsolute())) {
            path = Path.of(basepath, path.toString());
        }
        // Turn into a canonical path (e.g., remove '.' and '..')
        path = path.normalize();
        return path.toString();
    }

    private String fillMac() {
        String macStr = "unknown";
        try {
            Enumeration<NetworkInterface> networks = NetworkInterface.getNetworkInterfaces();
            while (networks.hasMoreElements()) {
                NetworkInterface network = networks.nextElement();
                byte[] mac = network.getHardwareAddress();

                if (mac != null) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < mac.length; i++) {
                        sb.append(String.format("%02X%s", mac[i], (i < mac.length - 1) ? "-" : ""));
                    }
                    macStr = sb.toString();
                }
            }
        } catch (SocketException e) {
            LOGGER.info("Couldn't get network MAC address for study log");
        }
        return macStr;
    }

    private Http.Cookie.SameSite fillIdCookiesSameSite(Config config) {
        String idCookiesSameSiteRaw = config.getString("jatos.idCookies.sameSite");
        if (idCookiesSameSiteRaw.equalsIgnoreCase("lax")) {
            return Http.Cookie.SameSite.LAX;
        } else if (idCookiesSameSiteRaw.equalsIgnoreCase("strict")) {
            return Http.Cookie.SameSite.STRICT;
        } else if (idCookiesSameSiteRaw.equalsIgnoreCase("none")) {
            return Http.Cookie.SameSite.NONE;
        } else {
            return null;
        }
    }

    /**
     * Reads durations, preserving the specified unit for bare numbers, including environment-variable strings.
     */
    public static Duration getDurationWithDefaultUnit(Config config, String path, ChronoUnit defaultUnit) {
        String value = config.getString(path).trim();
        if (value.matches("[+-]?[0-9]+")) {
            return Duration.of(Long.parseLong(value), defaultUnit);
        }
        return config.getDuration(path);
    }

    /**
     * Validate the global server origin once at startup. Empty or invalid addresses disable only this proxy.
     */
    @SuppressWarnings("SameParameterValue")
    private static String readOpenAiCompatibleServerUrl(Config config, String path) {
        String configured = config.getString(path).trim();
        if (configured.isEmpty()) return "";
        try {
            return HttpUtils.normalizeHttpOrigin(configured);
        } catch (IllegalArgumentException e) {
            // Do not include the URL or parsing exception: a malformed address could contain credentials.
            LOGGER.warn("Invalid configuration at " + path
                    + ": expected an HTTP(S) server address with an optional port, without credentials, API path, query or fragment. "
                    + "The OpenAI-compatible proxy is disabled.");
            return "";
        }
    }

    /**
     * Read and validate a provider's PKCE policy during configuration initialization.
     */
    private String readPkceMode(Config config, String path) {
        String pkceMode = config.getString(path);
        if (!List.of("off", "auto", "required").contains(pkceMode)) {
            throw new IllegalArgumentException("Invalid OIDC pkceMode at " + path + ": " + pkceMode);
        }
        return pkceMode;
    }

    /**
     * JATOS version (full version e.g. v3.11.1-alpha)
     */
    public static String getJatosVersion() {
        return jatosVersion;
    }

    /**
     * JATOS API version (different from the JATOS version)
     */
    public static String getJatosApiVersion() {
        return jatosApiVersion;
    }

    /**
     * Whether JATOS is configured as a server installation.
     */
    public static boolean isServer() {
        return isServer;
    }

    /**
     * Effective JATOS/Play application secret, or null when none is configured.
     */
    public static String getApplicationSecret() {
        return applicationSecret;
    }

    /**
     * JATOS' absolute base path in the file system without trailing '/.'
     */
    public static String getBasepath() {
        return basepath;
    }

    /**
     * Path in the file system to the study assets root directory. If the property is defined in the configuration file,
     * then use it as the base path. If property isn't defined, try in the default study path instead.
     */
    public static String getStudyAssetsRootPath() {
        return studyAssetsRootPath;
    }

    /**
     * Maximum size of an individual uploaded study asset.
     */
    public static long getStudyAssetsMaxFileSize() {
        return studyAssetsMaxFileSize;
    }

    /**
     * Is study logging enabled
     */
    public static boolean isStudyLogsEnabled() {
        return studyLogsEnabled;
    }

    /**
     * Path in the file system where JATOS stores its logs for each study
     */
    public static String getStudyLogsPath() {
        return studyLogsPath;
    }

    /**
     * Are file uploads via jatos.js allowed?
     */
    public static boolean isResultUploadsEnabled() {
        return resultUploadsEnabled;
    }

    /**
     * Path in the file system where JATOS stores uploaded result files
     */
    public static String getResultUploadsPath() {
        return resultUploadsPath;
    }

    /**
     * Max file size in bytes for a single uploaded file
     */
    public static long getResultUploadsMaxFileSize() {
        return resultUploadsMaxFileSize;
    }

    /**
     * Max size of all files uploaded during a single study run in bytes
     */
    public static long getResultUploadsLimitPerStudyRun() {
        return resultUploadsLimitPerStudyRun;
    }

    /**
     * Maximum size in bytes, applied separately to the archive and its extracted contents.
     */
    public static long getStudyArchiveMaxSize() {
        return studyArchiveMaxSize;
    }

    /**
     * Maximum number of ZIP entries in a study archive, including directories.
     */
    public static int getStudyArchiveMaxEntries() {
        return studyArchiveMaxEntries;
    }

    /**
     * Maximum size of the extracted study properties file in bytes.
     */
    public static long getStudyArchiveMaxPropertiesSize() {
        return studyArchiveMaxPropertiesSize;
    }

    /**
     * Memory threshold before a raw study archive spills to disk.
     */
    public static long getStudyArchiveMaxMemoryBuffer() {
        return studyArchiveMaxMemoryBuffer;
    }

    /**
     * Maximum size of ordinary in-memory HTTP request bodies.
     */
    public static long getHttpMaxMemoryBuffer() {
        return httpMaxMemoryBuffer;
    }

    /**
     * Maximal size of result data of one component result in Byte
     */
    public static long getResultDataMaxSize() {
        return resultDataMaxSize;
    }

    /**
     * Maximal number of results to be fetched from the DB at once
     */
    public static int getMaxResultsDbQuerySize() {
        return maxResultsDbQuerySize;
    }

    /**
     * Duration after which the Play session will time out (defined in application.conf)
     */
    public static Duration getUserSessionTimeout() {
        return userSessionTimeout;
    }

    /**
     * Duration a user can be inactive before they will be signed out (defined in application.conf)
     */
    public static Duration getUserSessionInactivity() {
        return userSessionInactivity;
    }

    /**
     * If true, the user has the possibility (a checkbox on the GUI's signin page) to keep the user session and to not
     * get signed out automatically due to user a session timeout (neither through normal timeout nor inactivity). If
     * set to true and the user chooses to keep being signed in, the user session is kept until the user signs out
     * manually or the session cookie is deleted.
     */
    public static boolean getUserSessionAllowKeepSignedin() {
        return userSessionAllowKeepSignedin;
    }

    /**
     * Database URL as defined in application.conf
     */
    public static String getDbUrl() {
        return dbUrl;
    }

    /**
     * Does JATOS use a MySQL or MariaDB database?
     */
    public static boolean usesMysql() {
        return getDbUrl().toLowerCase().contains("jdbc:mysql") || getDbUrl().toLowerCase().contains("jdbc:mariadb");
    }

    /**
     * Database driver as defined in application.conf
     */
    public static String getDbDriver() {
        return dbDriver;
    }

    /**
     * Database connection pool size
     */
    public static String getDbConnectionPoolSize() {
        return dbConnectionPoolSize;
    }

    /**
     * MAC address of the network interface
     */
    public static String getMac() {
        return mac;
    }

    /**
     * Message that will be displayed during user creation that describes password requirements
     */
    public static int getUserPasswordMinLength() {
        return userPasswordLength;
    }

    /**
     * Regex that will be used to check the password during user creation
     */
    public static Pair<String, String> getUserPasswordStrengthRegex() {
        return userPasswordStrengthRegexList.get(userPasswordStrength);
    }

    /**
     * Initial or forced admin password
     */
    public static String getUserAdminPassword() {
        return userAdminPassword;
    }

    /**
     * Whether an initial or forced admin password is configured.
     */
    public static boolean hasUserAdminPassword() {
        return !Strings.isNullOrEmpty(userAdminPassword);
    }

    /**
     * HTTP URL base path: will be the prefix for each URL, e.g. /jatos/test -> /myBasePath/jatos/test
     */
    public static String getJatosUrlBasePath() {
        return jatosUrlBasePath;
    }

    /**
     * If in update happened during the last startup, a message might be stored here
     */
    public static String getJatosUpdateMsg() {
        return jatosUpdateMsg;
    }

    /**
     * JATOS HTTP host address without protocol, port or IPv6 brackets; wildcard binds are mapped to loopback
     */
    public static String getJatosHttpAddress() {
        return jatosHttpAddress;
    }

    /**
     * Port JATOS is running on
     */
    public static int getJatosHttpPort() {
        return jatosHttpPort;
    }

    /**
     * LDAP URL (with port)
     */
    public static String getLdapUrl() {
        return ldapUrl;
    }

    /**
     * LDAP User attribute, e.g. 'uid' or 'cn'
     */
    public static String getLdapUserAttribute() {
        return ldapUserAttribute;
    }

    /**
     * LDAP base DNs (Distinguished Name)
     */
    public static List<String> getLdapBaseDn() {
        return ldapBaseDn;
    }

    /**
     * LDAP admin DN (Distinguished Name) - the admin user is used to search for the actual user that wants to log in
     */
    public static String getLdapAdminDn() {
        return ldapAdminDn;
    }

    /**
     * LDAP admin password
     */
    public static String getLdapAdminPassword() {
        return ldapAdminPassword;
    }

    /**
     * Whether an LDAP server URL is configured for sign-in.
     */
    public static boolean isLdapAllowed() {
        return !Strings.isNullOrEmpty(ldapUrl);
    }

    /**
     * Read timeout for the LDAP server
     */
    public static Duration getLdapTimeout() {
        return ldapTimeout;
    }

    /**
     * Whether a Google client ID is configured for sign-in.
     */
    public static boolean isOauthGoogleAllowed() {
        return !Strings.isNullOrEmpty(oauthGoogleClientId);
    }

    /**
     * Google Sign-in Client ID for OAuth / OpenId Connect (OIDC)
     */
    public static String getOauthGoogleClientId() {
        return oauthGoogleClientId;
    }

    /**
     * OpenId Connect (OIDC) allowed
     */
    public static boolean isOidcAllowed() {
        return !Strings.isNullOrEmpty(oidcClientId);
    }

    /**
     * OpenId Connect (OIDC) provider discovery URL (ends with ".well-known/openid-configuration")
     */
    public static String getOidcDiscoveryUrl() {
        return oidcDiscoveryUrl;
    }

    /**
     * OpenId Connect (OIDC) client ID
     */
    public static String getOidcClientId() {
        return oidcClientId;
    }

    /**
     * OpenId Connect (OIDC) client secret. Can be null if not used.
     */
    public static String getOidcClientSecret() {
        return oidcClientSecret;
    }

    /**
     * PKCE policy for OIDC sign-in: off, auto or required.
     */
    public static String getOidcPkceMode() {
        return oidcPkceMode;
    }

    /**
     * OpenId Connect (OIDC) scope (e.g. "openid", "profile", "email")
     */
    public static List<String> getOidcScope() {
        return oidcScope;
    }

    /**
     * OpenId Connect (OIDC) - Where should JATOS' username be taken from?
     */
    public static String getOidcUsernameFrom() {
        return oidcUsernameFrom;
    }

    /**
     * Whether email-based login may bypass the provider's verification claim.
     */
    public static boolean getOidcAllowUnverifiedEmail() {
        return oidcAllowUnverifiedEmail;
    }

    /**
     * OpenId Connect (OIDC) token signing algorithm (e.g. RS256)
     */
    public static String getOidcIdTokenSigningAlgorithm() {
        return oidcIdTokenSigningAlgorithm;
    }

    /**
     * Text of the OIDC button in the sign-in page
     */
    public static String getOidcSigninButtonText() {
        return oidcSigninButtonText;
    }

    /**
     * Logo URL of the OIDC button in the sign-in page
     */
    public static String getOidcSigninButtonLogoUrl() {
        return oidcSigninButtonLogoUrl;
    }

    /**
     * Success feedback text shown to the user if OIDC sign-in was successful
     */
    public static String getOidcSuccessFeedback() {
        return oidcSuccessFeedback;
    }

    /**
     * Whether an ORCID client ID is configured for sign-in.
     */
    public static boolean isOrcidAllowed() {
        return !Strings.isNullOrEmpty(orcidClientId);
    }

    /**
     * ORCID's OpenId Connect (OIDC) provider discovery URL (ends with ".well-known/openid-configuration")
     */
    public static String getOrcidDiscoveryUrl() {
        return orcidDiscoveryUrl;
    }

    /**
     * ORCID'S OpenId Connect (OIDC) client ID
     */
    public static String getOrcidClientId() {
        return orcidClientId;
    }

    /**
     * ORCID's OpenId Connect (OIDC) client secret.
     */
    public static String getOrcidClientSecret() {
        return orcidClientSecret;
    }

    /**
     * PKCE policy for ORCID sign-in: off, auto or required.
     */
    public static String getOrcidPkceMode() {
        return orcidPkceMode;
    }

    /**
     * ORCID's OpenId Connect (OIDC) scope (e.g. "openid", "profile", "email")
     */
    public static List<String> getOrcidScope() {
        return orcidScope;
    }

    /**
     * ORCID's OpenId Connect (OIDC) - Where should JATOS' username be taken from?
     */
    public static String getOrcidUsernameFrom() {
        return orcidUsernameFrom;
    }

    /**
     * Whether email-based login may bypass the provider's verification claim.
     */
    public static boolean getOrcidAllowUnverifiedEmail() {
        return orcidAllowUnverifiedEmail;
    }

    /**
     * ORCID's OpenId Connect (OIDC) token signing algorithm (e.g. RS256)
     */
    public static String getOrcidIdTokenSigningAlgorithm() {
        return orcidIdTokenSigningAlgorithm;
    }

    /**
     * Text of the ORCID button on the sign-in page
     */
    public static String getOrcidSigninButtonText() {
        return orcidSigninButtonText;
    }

    /**
     * Logo URL of the ORCID button on the sign-in page
     */
    public static String getOrcidSigninButtonLogoUrl() {
        return orcidSigninButtonLogoUrl;
    }

    /**
     * Success feedback text shown to the user if ORCID sign-in was successful.
     */
    public static String getOrcidSuccessFeedback() {
        return orcidSuccessFeedback;
    }

    /**
     * SRAM's OpenId Connect (OIDC) allowed
     */
    public static boolean isSramAllowed() {
        return !Strings.isNullOrEmpty(sramClientId);
    }

    /**
     * SRAM's OpenId Connect (OIDC) provider discovery URL (ends with ".well-known/openid-configuration")
     */
    public static String getSramDiscoveryUrl() {
        return sramDiscoveryUrl;
    }

    /**
     * SRAM'S OpenId Connect (OIDC) client ID
     */
    public static String getSramClientId() {
        return sramClientId;
    }

    /**
     * SRAM's OpenId Connect (OIDC) client secret.
     */
    public static String getSramClientSecret() {
        return sramClientSecret;
    }

    /**
     * PKCE policy for SRAM sign-in: off, auto or required.
     */
    public static String getSramPkceMode() {
        return sramPkceMode;
    }

    /**
     * SRAM's OpenId Connect (OIDC) scope (e.g. "openid", "profile", "email")
     */
    public static List<String> getSramScope() {
        return sramScope;
    }

    /**
     * SRAM's OpenId Connect (OIDC) - Where should JATOS' username be taken from?
     */
    public static String getSramUsernameFrom() {
        return sramUsernameFrom;
    }

    /**
     * Whether email-based login may bypass the provider's verification claim.
     */
    public static boolean getSramAllowUnverifiedEmail() {
        return sramAllowUnverifiedEmail;
    }

    /**
     * SRAM's OpenId Connect (OIDC) token signing algorithm (e.g. RS256)
     */
    public static String getSramIdTokenSigningAlgorithm() {
        return sramIdTokenSigningAlgorithm;
    }

    /**
     * Text of the SRAM button on the sign-in page
     */
    public static String getSramSigninButtonText() {
        return sramSigninButtonText;
    }

    /**
     * Logo URL of SRAM button on the sign-in page
     */
    public static String getSramSigninButtonLogoUrl() {
        return sramSigninButtonLogoUrl;
    }

    /**
     * Success feedback text shown to the user if SRAM sign-in was successful.
     */
    public static String getSramSuccessFeedback() {
        return sramSuccessFeedback;
    }

    /**
     * SURFconext OpenId Connect (OIDC) allowed
     */
    public static boolean isConextAllowed() {
        return !Strings.isNullOrEmpty(conextClientId);
    }

    /**
     * SURFconext OpenId Connect (OIDC) provider discovery URL (ends with ".well-known/openid-configuration")
     */
    public static String getConextDiscoveryUrl() {
        return conextDiscoveryUrl;
    }

    /**
     * SURFconext OpenId Connect (OIDC) client ID
     */
    public static String getConextClientId() {
        return conextClientId;
    }

    /**
     * SURFconext OpenId Connect (OIDC) client secret.
     */
    public static String getConextClientSecret() {
        return conextClientSecret;
    }

    /**
     * PKCE policy for Conext sign-in: off, auto or required.
     */
    public static String getConextPkceMode() {
        return conextPkceMode;
    }

    /**
     * SURFconext OpenId Connect (OIDC) scope (e.g. "openid", "profile", "email"). SURFconext ignores scopes other than
     * "openid" (see:
     * https://servicedesk.surf.nl/wiki/spaces/IAM/pages/128909987/OpenID+Connect+features#OpenIDConnectfeatures-Scopes)
     */
    public static List<String> getConextScope() {
        return conextScope;
    }

    /**
     * SURFconext OpenId Connect (OIDC) - Where should JATOS' username be taken from?
     */
    public static String getConextUsernameFrom() {
        return conextUsernameFrom;
    }

    /**
     * Whether email-based login may bypass the provider's verification claim.
     */
    public static boolean getConextAllowUnverifiedEmail() {
        return conextAllowUnverifiedEmail;
    }

    /**
     * SURFconext OpenId Connect (OIDC) token signing algorithm (e.g. RS256)
     */
    public static String getConextIdTokenSigningAlgorithm() {
        return conextIdTokenSigningAlgorithm;
    }

    /**
     * Text of SURFconext button on the sign-in page
     */
    public static String getConextSigninButtonText() {
        return conextSigninButtonText;
    }

    /**
     * Logo URL of SURFconext button on the sign-in page
     */
    public static String getConextSigninButtonLogoUrl() {
        return conextSigninButtonLogoUrl;
    }

    /**
     * Success feedback text shown to the user if SRAM sign-in was successful.
     */
    public static String getConextSuccessFeedback() {
        return conextSuccessFeedback;
    }

    /**
     * URL to the terms of use that will be shown in a link on the home page
     */
    public static String getTermsOfUseUrl() {
        return termsOfUseUrl;
    }

    /**
     * URL where some static HTML can be found that can be shown instead of the default welcome message on the home
     * page
     */
    public static String getBrandingUrl() {
        return brandingUrl;
    }

    /**
     * Whether a custom home-page branding URL is configured.
     */
    public static boolean hasBranding() {
        return !Strings.isNullOrEmpty(brandingUrl);
    }

    /**
     * Locale used in the GUI. If not set, the browser's 'navigator.language' is used.
     */
    public static String getLocale() {
        return locale;
    }

    /**
     * If true, a study owner is allowed to add all users that exist on this JATOS server to be added at once as members
     * of a study
     */
    public static boolean isStudyOwnerAllowedToAddAllUsers() {
        return studyOwnerAllowedToAddAllUsers;
    }

    /**
     * If true, the ID cookies' secure attribute will be set
     */
    public static boolean isIdCookiesSecure() {
        return idCookiesSecure;
    }

    /**
     * Which SameSite attribute the ID cookies should set
     */
    public static Http.Cookie.SameSite getIdCookiesSameSite() {
        return idCookiesSameSite;
    }

    /**
     * Max number of ID cookies
     */
    public static int getIdCookiesLimit() {
        return idCookiesLimit;
    }

    /**
     * If false, the study assets folder size won't be calculated for the study manager page. Sometimes the filesystem
     * is too slow to allow this.
     */
    public static boolean showStudyAssetsSizeInStudyManager() {
        return showStudyAssetsSizeInStudyManager;
    }

    /**
     * If false, the result data size won't be calculated for the study manager page. Sometimes the database is too slow
     * to allow this.
     */
    public static boolean showResultDataSizeInStudyManager() {
        return showResultDataSizeInStudyManager;
    }

    /**
     * If false, the study result file size won't be calculated for the study manager page. Sometimes the filesystem is
     * too slow to allow this.
     */
    public static boolean showResultFileSizeInStudyManager() {
        return showResultFileSizeInStudyManager;
    }

    /**
     * If true, it is allowed to grant users the Superuser role
     */
    public static boolean isUserRoleAllowSuperuser() {
        return userRoleAllowSuperuser;
    }

    /**
     * Whether the embedded MCP endpoint is enabled.
     */
    public static boolean isJatosMcpEnabled() {
        return jatosMcpEnabled;
    }

    /**
     * Exact browser origins allowed to access the MCP endpoint.
     */
    public static List<String> getJatosMcpAllowedOrigins() {
        return jatosMcpAllowedOrigins;
    }

    /**
     * Timeout for MCP's internal API requests and response streams.
     */
    public static Duration getJatosMcpApiTimeout() {
        return jatosMcpApiTimeout;
    }

    /**
     * Maximum MCP request body size, including Base64 text for imports.
     */
    public static long getJatosMcpMaxRequestSize() {
        return jatosMcpMaxRequestSize;
    }

    /**
     * Maximum internal API response size in bytes.
     */
    public static long getJatosMcpMaxResponseSize() {
        return jatosMcpMaxResponseSize;
    }

    /**
     * If true, it is allowed to use JATOS' API
     */
    public static boolean isJatosApiAllowed() {
        return jatosApiAllowed;
    }

    /**
     * Is it allowed to generate new tokens via the API?
     */
    public static boolean isJatosApiTokensApiGenerationAllowed() {
        return jatosApiTokensApiGenerationAllowed;
    }

    /**
     * The duration for which a token generated via the API remains valid after its creation. This setting does not
     * apply to tokens created via the GUI.
     */
    public static Duration getJatosApiTokensApiGenerationExpiresAfter() {
        return jatosApiTokensApiGenerationExpiresAfter;
    }

    /**
     * Path where the application logs are located
     */
    public static String getLogsPath() {
        return logsPath;
    }

    /**
     * Base name of JATOS log files without the suffix ('.log' or '.gz'). The default is 'application'.
     */
    public static String getLogsFilename() {
        return logsFilename + ".log";
    }

    /**
     * Log appender: can be 'ASYNCFILE' (default) or 'ASYNCSTDOUT'
     */
    public static String getLogsAppender() {
        return logsAppender;
    }

    /**
     *
     * Returns true if the Logger logs to STDOUT and false otherwise.
     */
    public static boolean isLogsAppenderStdOut() {
        return "ASYNCSTDOUT".equals(logsAppender) || "STDOUT".equals(logsAppender);
    }

    /**
     * Request categories logged by RequestLoggingFilter.
     */
    public static List<String> getLogsRequestCategories() {
        return logsRequestCategories;
    }

    /**
     * Path to the JATOS tmp directory. If not set, it is System.getProperty("java.io.tmpdir").
     */
    public static String getTmpPath() {
        return tmpPath;
    }

    /**
     * True indicates that this JATOS runs with others in a cluster
     */
    public static boolean isMultiNode() {
        return multiNode;
    }

    /**
     * Time to wait for another node to acknowledge a group message.
     */
    public static Duration getGroupMessageAckTimeout() {
        return groupMessageAckTimeout;
    }

    /**
     * JATOS' thread pool size
     */
    public static String getThreadPoolSize() {
        return threadPoolSize;
    }

    /**
     * Thread pool size for study assets I/O
     */
    public static String getStudyAssetsThreadPoolSize() {
        return studyAssetsThreadPoolSize;
    }

    /**
     * File extension of study archive files
     */
    public static String getStudyArchiveSuffix() {
        return studyArchiveSuffix;
    }

    /**
     * File extension of result archive files
     */
    public static String getResultsArchiveSuffix() {
        return resultsArchiveSuffix;
    }

    /**
     * True if the group cleaning is allowed
     */
    public static boolean isGroupsCleaningAllowed() {
        return groupsCleaningAllowed;
    }

    /**
     * Interval between group cleaner runs.
     */
    public static Duration getGroupsCleaningInterval() {
        return groupsCleaningInterval;
    }

    /**
     * Duration after which a group member is regarded as idle.
     */
    public static Duration getGroupsCleaningMemberIdleAfter() {
        return groupsCleaningMemberIdleAfter;
    }

    /**
     * StudyResult's lastSeenDate is updated only if its current value is older than this threshold (in seconds).
     */
    public static Duration getLastSeenDateUpdateThreshold() {
        return lastSeenDateUpdateThreshold;
    }

    /**
     * Whether the OpenAI proxy is enabled in the global configuration.
     */
    public static boolean isOpenAiProxyAllowed() {
        return openAiProxyAllowed;
    }

    /**
     * OpenAI API key
     */
    public static String getOpenAiProxyApiKey() {
        return openAiProxyApiKey;
    }

    /**
     * Returns allowed OpenAI API paths, including wildcard patterns.
     */
    public static List<String> getOpenAiProxyAllowedPaths() {
        return openAiProxyAllowedPaths;
    }

    /**
     * Returns the maximum number of calls allowed to the OpenAI API.
     */
    public static int getOpenAiProxyCallLimit() {
        return openAiProxyCallLimit;
    }

    /**
     * Returns the maximum number of seconds to wait for OpenAI API response.
     */
    public static Duration getOpenAiProxyTimeout() {
        return openAiProxyTimeout;
    }

    /**
     * Get the list of allowed root folders for study connections.
     */
    public static List<String> getStudyConnectionsLocalFolderAllowedRoots() {
        return studyConnectionsLocalFolderAllowedRoots;
    }

    /**
     * The git network timeout
     */
    public static Duration getStudyConnectionsGitTimeout() {
        return studyConnectionsGitTimeout;
    }

    /**
     * The Git origin contains only scheme, host and optional port, never a repository path.
     */
    public static String getStudyConnectionsGitCredentialsOrigin() {
        return studyConnectionsGitCredentialsOrigin;
    }

    /**
     * The Git username
     */
    public static String getStudyConnectionsGitCredentialsUsername() {
        return studyConnectionsGitCredentialsUsername;
    }

    /**
     * The Git password or token
     */
    public static String getStudyConnectionsGitCredentialsSecret() {
        return studyConnectionsGitCredentialsSecret;
    }

    /**
     * Author and committer identity for study pushes.
     */
    public static String getStudyConnectionsGitIdentityName() {
        return studyConnectionsGitIdentityName;
    }

    /**
     * Author and committer's email for study pushes.
     */
    public static String getStudyConnectionsGitIdentityEmail() {
        return studyConnectionsGitIdentityEmail;
    }

    /**
     * Use name/email of the signed-in user for git pushes; missing fields use the default identity.
     */
    public static boolean isStudyConnectionsGitIdentityUseUserDetails() {
        return studyConnectionsGitIdentityUseUserDetails;
    }

    /**
     * Whether the OpenAI-compatible server proxy is enabled in the global configuration.
     */
    public static boolean isOpenAiCompatibleProxyAllowed() {
        return openaiCompatibleProxyAllowed;
    }

    /**
     * Optional global Bearer API key for the OpenAI-compatible server.
     */
    public static String getOpenAiCompatibleProxyApiKey() {
        return openaiCompatibleProxyApiKey;
    }

    /**
     * Validated global server origin, or an empty string if missing or invalid.
     */
    public static String getOpenAiCompatibleProxyServerUrl() {
        return openaiCompatibleProxyServerUrl;
    }

    /**
     * Globally allowed OpenAI-compatible server API paths, including wildcard patterns.
     */
    public static List<String> getOpenAiCompatibleProxyAllowedPaths() {
        return openaiCompatibleProxyAllowedPaths;
    }

    /**
     * Global OpenAI-compatible server call limit per study run; -1 means unlimited.
     */
    public static int getOpenAiCompatibleProxyCallLimit() {
        return openaiCompatibleProxyCallLimit;
    }

    /**
     * Global timeout for OpenAI-compatible server proxy requests.
     */
    public static Duration getOpenAiCompatibleProxyTimeout() {
        return openaiCompatibleProxyTimeout;
    }

    /**
     * Whether the Gemini proxy is enabled in the global configuration.
     */
    public static boolean isGeminiProxyAllowed() {
        return geminiProxyAllowed;
    }

    /**
     * Global Gemini API key.
     */
    public static String getGeminiProxyApiKey() {
        return geminiProxyApiKey;
    }

    /**
     * Globally allowed Gemini API paths, including wildcard patterns.
     */
    public static List<String> getGeminiProxyAllowedPaths() {
        return geminiProxyAllowedPaths;
    }

    /**
     * Global Gemini call limit per study run; -1 means unlimited.
     */
    public static int getGeminiProxyCallLimit() {
        return geminiProxyCallLimit;
    }

    /**
     * Global timeout for Gemini proxy requests.
     */
    public static Duration getGeminiProxyTimeout() {
        return geminiProxyTimeout;
    }

    /**
     * Whether the Mistral proxy is enabled in the global configuration.
     */
    public static boolean isMistralProxyAllowed() {
        return mistralProxyAllowed;
    }

    /**
     * Global Mistral API key.
     */
    public static String getMistralProxyApiKey() {
        return mistralProxyApiKey;
    }

    /**
     * Globally allowed Mistral API paths, including wildcard patterns.
     */
    public static List<String> getMistralProxyAllowedPaths() {
        return mistralProxyAllowedPaths;
    }

    /**
     * Global Mistral call limit per study run; -1 means unlimited.
     */
    public static int getMistralProxyCallLimit() {
        return mistralProxyCallLimit;
    }

    /**
     * Global timeout for Mistral proxy requests.
     */
    public static Duration getMistralProxyTimeout() {
        return mistralProxyTimeout;
    }

    /**
     * Whether the Anthropic proxy is enabled in the global configuration.
     */
    public static boolean isAnthropicProxyAllowed() {
        return anthropicProxyAllowed;
    }

    /**
     * Global Anthropic API key.
     */
    public static String getAnthropicProxyApiKey() {
        return anthropicProxyApiKey;
    }

    /**
     * Globally allowed Anthropic API paths, including wildcard patterns.
     */
    public static List<String> getAnthropicProxyAllowedPaths() {
        return anthropicProxyAllowedPaths;
    }

    /**
     * Global Anthropic call limit per study run; -1 means unlimited.
     */
    public static int getAnthropicProxyCallLimit() {
        return anthropicProxyCallLimit;
    }

    /**
     * Global timeout for Anthropic proxy requests.
     */
    public static Duration getAnthropicProxyTimeout() {
        return anthropicProxyTimeout;
    }

    /**
     * Global Anthropic API version sent in the anthropic-version header.
     */
    public static String getAnthropicProxyApiVersion() {
        return anthropicProxyApiVersion;
    }

    /**
     * Optional global Anthropic workspace ID.
     */
    public static String getAnthropicProxyWorkspaceId() {
        return anthropicProxyWorkspaceId;
    }

    /**
     * Optional global OpenAI organization ID.
     */
    public static String getOpenAiProxyOrganizationId() {
        return openAiProxyOrganizationId;
    }

    /**
     * Optional global OpenAI project ID.
     */
    public static String getOpenAiProxyProjectId() {
        return openAiProxyProjectId;
    }

    public static boolean isStudyCatalogEnabled() {
        return studyCatalogEnabled;
    }

    public static String getStudyCatalogUrl() {
        return studyCatalogUrl;
    }

    public static Duration getStudyCatalogCacheDuration() {
        return studyCatalogCacheDuration;
    }

    public static long getStudyCatalogMaxFeedSize() {
        return studyCatalogMaxFeedSize;
    }

    public static long getStudyCatalogMaxDownloadSize() {
        return studyCatalogMaxDownloadSize;
    }

    public static Duration getStudyCatalogDownloadTimeout() {
        return studyCatalogDownloadTimeout;
    }

    public static List<String> getStudyCatalogAllowedPrivateHosts() {
        return studyCatalogAllowedPrivateHosts;
    }

}
