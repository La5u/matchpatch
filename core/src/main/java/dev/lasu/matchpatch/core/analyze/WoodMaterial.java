package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.ItemInfo;
import java.util.Set;
import java.util.regex.Pattern;

final class WoodMaterial {
    private static final Pattern PLANK = Pattern.compile("^(.+)_planks?$");
    private static final Pattern LOG = Pattern.compile("^(?:stripped_)?(.+?)_(?:logs?|stems?|hyphae|wood)$");
    private static final Set<String> LOG_SUFFIXES = Set.of("_log", "_stem", "_hyphae", "_wood");

    private WoodMaterial() {}

    static String plankFamily(String name) {
        var match = PLANK.matcher(name);
        return match.matches() ? match.group(1) : null;
    }

    static String logFamily(String name) {
        if (name.equals("bamboo_block") || name.equals("stripped_bamboo_block")) {
            return "bamboo";
        }
        var match = LOG.matcher(name);
        return match.matches() ? match.group(1) : null;
    }

    static boolean looksLikePlank(ItemInfo item, Set<String> tags, Set<String> itemIds) {
        if (!item.isBlockItem()) {
            return false;
        }
        String family = plankFamily(ItemNames.basename(item.id()));
        if (family == null || isVariant(family, tags)) {
            return false;
        }
        String base = sibling(item, family);
        return LOG_SUFFIXES.stream().anyMatch(suffix -> itemIds.contains(base + suffix))
                || (itemIds.contains(base + "_bookshelf") && itemIds.contains(base + "_chiseled_bookshelf"));
    }

    static boolean looksLikeLog(ItemInfo item, Set<String> tags, Set<String> itemIds) {
        if (!item.isBlockItem()) {
            return false;
        }
        String family = logFamily(ItemNames.basename(item.id()));
        return family != null && !isVariant(family, tags)
                && itemIds.contains(sibling(item, family) + "_planks");
    }

    private static boolean isVariant(String family, Set<String> tags) {
        if (family.startsWith("reinforced_") || family.startsWith("hollow_")) {
            return true;
        }
        // A species-specific tag can identify the source of a finish such as nailed birch.
        for (String tag : tags) {
            String name = ItemNames.basename(tag);
            String base = plankFamily(name);
            if (base == null) {
                base = logFamily(name);
            }
            if (base != null && family.endsWith("_" + base)) {
                return true;
            }
        }
        return false;
    }

    private static String sibling(ItemInfo item, String name) {
        String id = item.id();
        return id.substring(0, Math.max(id.indexOf(':'), id.lastIndexOf('/')) + 1) + name;
    }
}
