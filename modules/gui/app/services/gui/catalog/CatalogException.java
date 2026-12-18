package services.gui.catalog;

import java.io.IOException;

/**
 * Only these fixed messages may be returned to catalog users.
 */
public final class CatalogException extends IOException {

    public enum Reason {
        UNAVAILABLE("Could not load the study catalog. Try refreshing it later."),
        INVALID_CATALOG("The study catalog format is invalid or unsupported."),
        TIMEOUT("The download timed out. Please try again."),
        TOO_LARGE("The download exceeds the server's size limit."),
        PROPERTIES_TOO_LARGE("The .jas study properties file exceeds the server's size limit."),
        UNKNOWN_STUDY("This study is no longer available in the catalog."),
        INCOMPATIBLE("This study requires a newer JATOS version."),
        GIT("Use Clone from Git to import this study."),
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
