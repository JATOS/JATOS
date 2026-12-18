package general.common;

import java.util.regex.Pattern;

/**
 * Normalizes and compares JATOS versions for update checks and Study Catalog compatibility. Both checks use only the
 * numeric major, minor and patch components.
 */
public final class JatosVersion {

    /**
     * Matches three numeric components separated by literal dots, e.g. 3.12.0.
     */
    private static final Pattern NORMALIZED_VERSION = Pattern.compile("\\d+\\.\\d+\\.\\d+");

    // @formatter:off
    /**
     * Matches the entire version string, e.g. v3.12.0-rc1+build.42
     *
     * [vgjn]? accepts one optional tag prefix, usually v. Historical JATOS tags also used g, j and n.
     *
     * (\d+\.\d+\.\d+) captures three groups of digits separated by literal dots as a single value in group 1, e.g. 3.12.0.
     *
     * (?:[-+].*)? optionally matches a dash or plus sign and the rest of the string without capturing it, so suffix
     * digits never become part of the patch number.
     */
    // @formatter:on
    private static final Pattern VERSION = Pattern.compile("[vgjn]?(" + NORMALIZED_VERSION.pattern() + ")(?:[-+].*)?");

    private JatosVersion() {
    }

    /**
     * Returns whether the version is already in major.minor.patch format without a prefix or suffix.
     */
    public static boolean isNormalized(String version) {
        return NORMALIZED_VERSION.matcher(version).matches();
    }

    /**
     * Returns the captured major.minor.patch string, e.g. 3.12.0 for v3.12.0-rc1.
     *
     * @throws IllegalArgumentException if the version does not match {@link #VERSION}
     */
    public static String normalize(String version) {
        var matcher = VERSION.matcher(version);
        if (!matcher.matches()) throw new IllegalArgumentException("Invalid JATOS version");
        return matcher.group(1);
    }

    /**
     * Compares normalized versions numerically, starting with the major component. Both arguments must be in
     * major.minor.patch format. Use {@link #normalize(String)} first for release tags and versions with
     * suffixes.
     *
     * @return a negative number if the first version is older, zero if equal, or a positive number if newer
     * @throws NumberFormatException if a compared component cannot be parsed as an int
     */
    public static int compare(String first, String second) {
        String[] left = first.split("\\.");
        String[] right = second.split("\\.");
        for (int i = 0; i < left.length; i++) {
            int diff = Integer.compare(Integer.parseInt(left[i]), Integer.parseInt(right[i]));
            if (diff != 0) return diff;
        }
        return 0;
    }
}
