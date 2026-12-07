package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.ItemInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

final class UtilityTagDetector {
    private static final String FLOWERS = "minecraft:flowers";
    private static final String DRINKS = "toughasnails:drinks";
    private static final Set<String> THIRST_MODS = Set.of("toughasnails", "thirst", "thirst_was_taken");
    private static final Pattern KNIFE_EXCLUSION = ItemNames.tokens(
            "crates?|templates?|sheaths?|sheathed|cases?|stands?|throwing");
    private static final Pattern FLOWER_NAME = Pattern.compile(
            "(?:.*_)?(?:flower|blossom|rose|tulip|orchid|daisy|lily|poppy|lavender|hydrangea|marigold|violet|clover|daffodil|hyacinth|buttercup|"
                    + "dandelion|allium|sunflower|cornflower|bellflower|coneflower|wildflower|glowflower|waterlily|lilac|peony|bluebell|snowdrop|"
                    + "azalea_blossom|azure_bluet|lily_of_the_valley|rose_bush|wither_rose)");
    private static final Pattern FLOWER_EXCLUSION = ItemNames.tokens(
            "potted|petals?|dye|stew|soup|tea|seed[^_]*|wallpaper|carpet|banner|pot|vase|wreath|garland|bricks?[^_]*|planks?[^_]*|wood|logs?|leaves|sapling|crates?|bags?|track|armchair|shutter|mechanical");
    private static final Pattern SEED_CONTAINER = ItemNames.tokens("seed_(?:bags?|pouch(?:es)?|oil|crates?)");
    private static final Pattern SEED_SNACK = Pattern.compile("(?:roasted|cooked|toasted)_(?:.*_)?seeds");
    private static final Pattern DRINK_NAME = Pattern.compile(
            ".+_(?:juice|tea|cider|wine|coffee|latte|smoothie|lemonade|soda|milkshake|ale|beer|mead)");
    private static final Pattern DRINK_EXCLUSION = ItemNames.tokens(
            "crates?|kegs?|barrels?|leaf|leaves|beans?|bags?|powder(?:ed)?|dried|seeds?|dye|ink|oil|acid|poison|syrup|sauce|stew|soup|extract");

    private UtilityTagDetector() {}

    static boolean hasThirstMod(RegistrySnapshot snapshot) {
        return snapshot.mods().stream().map(mod -> mod.modId())
                .anyMatch(id -> id != null && THIRST_MODS.contains(id))
                || (snapshot.mods().isEmpty() && snapshot.tags().keySet().stream()
                        .anyMatch(tag -> tag.startsWith("toughasnails:") || tag.startsWith("#toughasnails:")));
    }

    static void addFindings(List<UntaggedFinding> findings, ItemInfo item, Set<String> tags,
                            String namespace, boolean hasThirstMod) {
        String name = ItemNames.basename(item.id());
        if (name.endsWith("_sapling") && !name.startsWith("potted_")
                && !name.contains("sapling_crate") && !name.contains("sapling_bag")) {
            add(findings, item, tags, "sapling", "minecraft:saplings", "Sapling item ID");
        }
        if (item.isBlockItem()) {
            if (FLOWER_NAME.matcher(name).matches() && !FLOWER_EXCLUSION.matcher(name).find()
                    && !tags.contains("minecraft:small_flowers") && !tags.contains("minecraft:tall_flowers")) {
                add(findings, item, tags, "flower", FLOWERS, "Flower block item ID");
            }
            return;
        }
        // AE2's cutting knives are specialized crafting tools.
        if (name.endsWith("_knife") && !KNIFE_EXCLUSION.matcher(name).find() && !tags.contains("ae2:knife")
                && !"aether:lightning_knife".equals(item.id())) {
            String tag = "forge".equals(namespace) ? "forge:tools/knives" : namespace + ":tools/knife";
            add(findings, item, tags, "knife", tag, "Knife item ID");
        }
        if ((name.endsWith("_seed") || name.endsWith("_seeds"))
                && !SEED_CONTAINER.matcher(name).find() && !SEED_SNACK.matcher(name).matches()) {
            add(findings, item, tags, "seed", namespace + ":seeds", "Seed item ID");
        }
        if (hasThirstMod && DRINK_NAME.matcher(name).matches() && !DRINK_EXCLUSION.matcher(name).find()
                && !DRINK_EXCLUSION.matcher(ItemNames.normalize(item.displayName())).find()
                && tags.stream().noneMatch(tag -> tag.startsWith("toughasnails:") && ItemNames.path(tag).contains("drink"))) {
            add(findings, item, tags, "toughasnails_drink", DRINKS, "Drink item ID");
        }
    }

    private static void add(List<UntaggedFinding> findings, ItemInfo item, Set<String> tags,
                            String category, String tag, String reason) {
        if (!tags.contains(tag)) {
            findings.add(new UntaggedFinding("untagged:" + item.id() + "->" + tag,
                    item.id(), item.modId(), item.displayName(), category, tag, 0.94,
                    reason + "; missing #" + tag, List.copyOf(tags), item.isFood(), item.nutrition()));
        }
    }
}
