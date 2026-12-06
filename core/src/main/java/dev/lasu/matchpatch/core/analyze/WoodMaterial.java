package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.ItemInfo;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

final class WoodMaterial {
    private static final Pattern PLANK = Pattern.compile("^(.+)_planks?$");
    private static final List<String> LOG_FORMS = List.of("log", "logs", "stem", "stems", "hyphae", "wood");
    private static final Pattern LOG = Pattern.compile(
            "^(?:stripped_)?(.+?)_(?:" + String.join("|", LOG_FORMS) + ")$");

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
        String strippedBase = sibling(item, "stripped_" + family);
        return (family.equals("bamboo") && hasSiblingForm(itemIds, base, strippedBase, "block"))
                || LOG_FORMS.stream().anyMatch(form -> hasSiblingForm(itemIds, base, strippedBase, form))
                || (itemIds.contains(base + "_bookshelf") && itemIds.contains(base + "_chiseled_bookshelf"));
    }

    private static boolean hasSiblingForm(Set<String> itemIds, String base, String strippedBase, String form) {
        return itemIds.contains(base + "_" + form) || itemIds.contains(strippedBase + "_" + form);
    }

    static boolean looksLikeLog(ItemInfo item, Set<String> tags, Set<String> itemIds) {
        if (!item.isBlockItem()) {
            return false;
        }
        String family = logFamily(ItemNames.basename(item.id()));
        if (family == null || isVariant(family, tags)) {
            return false;
        }
        String base = sibling(item, family);
        return itemIds.contains(base + "_planks") || itemIds.contains(base + "_plank");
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
