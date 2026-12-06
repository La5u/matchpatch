package dev.lasu.compatlens.core.analyze;

import dev.lasu.compatlens.core.model.ItemInfo;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

final class ItemNames {
    private static final Pattern DIACRITICS = Pattern.compile("\\p{M}+");
    private static final Pattern CAMEL_CASE_BOUNDARY = Pattern.compile("(?<=[a-z])(?=[A-Z])");
    private static final Pattern NON_ALPHANUMERIC = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern OUTER_UNDERSCORE = Pattern.compile("^_|_$");

    private ItemNames() {}

    static String normalize(String text) {
        if (text == null) {
            return "";
        }
        String words = CAMEL_CASE_BOUNDARY.matcher(text).replaceAll("_");
        words = DIACRITICS.matcher(Normalizer.normalize(words, Normalizer.Form.NFKD)).replaceAll("");
        words = NON_ALPHANUMERIC.matcher(words.toLowerCase(Locale.ROOT)).replaceAll("_");
        return OUTER_UNDERSCORE.matcher(words).replaceAll("");
    }

    static String path(String resourceId) {
        return resourceId.substring(resourceId.indexOf(':') + 1);
    }

    static String basename(String resourceId) {
        String path = path(resourceId);
        return path.substring(path.lastIndexOf('/') + 1);
    }

    static String namespace(String resourceId) {
        int separator = resourceId.indexOf(':');
        return separator < 0 ? "" : resourceId.substring(0, separator);
    }

    static boolean modded(ItemInfo item) {
        return !"minecraft".equals(item.modId()) && !"minecraft".equals(namespace(item.id()));
    }

    static Pattern tokens(String alternatives) {
        return Pattern.compile("(?:^|_)(?:" + alternatives + ")(?:_|$)");
    }
}
