package services.gui.catalog;

import exceptions.common.JatosException;

import java.io.Serial;

/**
 * Provides fixed, user-facing messages for catalog errors.
 */
public final class CatalogException extends JatosException {

    @Serial
    private static final long serialVersionUID = 1L;

    public enum Reason {
        UNAVAILABLE("Could not load the study catalog. Try refreshing it later."),
        INVALID_CATALOG("The study catalog format is invalid or unsupported."),
        TIMEOUT("The download timed out. Please try again."),
        TOO_LARGE("The download exceeds the server's size limit."),
        PROPERTIES_TOO_LARGE("The .jas study properties file exceeds the server's size limit."),
        UNKNOWN_STUDY("This study is no longer available in the catalog."),
        INCOMPATIBLE("This study requires a newer JATOS version."),
        GIT_BLOCKED("This Git origin is not enabled for catalog imports."),
        GIT_REF("The requested Git branch or tag is missing or ambiguous, or the SHA does not identify a commit. Check the catalog entry."),
        GIT_FETCH("Could not fetch the Git study. Check that the repository is publicly accessible."),
        INVALID_GIT_STUDY("The repository must contain one valid .jas study file at its root."),
        INVALID_ARCHIVE("The downloaded file is not a valid JATOS study archive.");

        private final String message;

        Reason(String message) {
            this.message = message;
        }
    }

    CatalogException(Reason reason) {
        this(reason, null);
    }

    CatalogException(Reason reason, Throwable cause) {
        super(reason.message, cause);
    }
}
