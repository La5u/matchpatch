package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.ItemInfo;
import java.util.EnumSet;
import java.util.Set;
import java.util.regex.Pattern;

import static dev.lasu.matchpatch.core.analyze.IngredientCategory.*;
import static dev.lasu.matchpatch.core.analyze.ItemNames.tokens;

final class MaterialForms {
    private static final Set<IngredientCategory> CATEGORIES = EnumSet.range(STONE, ROPE);
    private static final Pattern STONE_SHAPE = tokens(
            "bricks?|tiles?|slabs?|stairs?|walls?|pillars?|ore|pavers?|pebbles?|dust|furnace|backpacks?");
    private static final Pattern STONE_FINISH = tokens("polished|smooth|cut|mossy|chiseled|reinforced|infested|carved");
    private static final Pattern NON_RAW_STONE = tokens("cobble|cobbled|cobblestone|sandstone|deepslate");
    private static final Pattern SANDSTONE_OR_DEEPSLATE = tokens("sandstone|deepslate");
    private static final Pattern COBBLE_OR_DEEPSLATE = tokens("cobble|cobbled|cobblestone|deepslate");
    private static final Pattern DEEPSLATE_NAME = tokens("deepslate");
    private static final Pattern COBBLE_FAMILY = Pattern.compile("(?:[a-z0-9]+_)+cobblestone");
    private static final Pattern LOOSE_BRICK = Pattern.compile("(?:[a-z0-9]+_)*brick");
    private static final Pattern BRICK_VARIANT = tokens("nether|decorative|mossy|chiseled|slabs?|stairs?|walls?|fences?|blocks?|bricks");
    private static final Pattern PUMPKIN = Pattern.compile("(?:[a-z0-9]+_)*pumpkin");
    private static final Pattern PUMPKIN_TOKEN = tokens("pumpkins?");
    private static final Pattern PUMPKIN_OTHER = tokens(
            "stuffed|roasted|cooked|mini|potted|jack_o_lantern|seeds?|slices?|pies?|soups?|"
                    + "shelves?|bookshelves|backpacks?|lanterns?|heads?|helmets?|stems?|crates?|blocks?");
    private static final Pattern MELON = Pattern.compile("(?:[a-z0-9]+_)*[a-z0-9]*melon_slices?");
    private static final Pattern MELON_OTHER = tokens(
            "dried|glistering|candied|roasted|golden|pickled|blocks?|seeds?|juices?|salads?|smoothies?|popsicles?");
    private static final Pattern BOTTLED_HONEY = Pattern.compile("(?:[a-z0-9]+_)*honey_bottle|bottle_of_(?:[a-z0-9]+_)*honey");
    private static final Pattern HONEYCOMB_ITEM = Pattern.compile("(?:[a-z0-9]+_)*honeycomb");
    private static final Pattern NOT_BOTTLED_HONEY = tokens("blocks?|comb|honeycomb|buckets?|jars?|combs?");
    private static final Pattern NOT_HONEYCOMB = tokens("blocks?|bottles?|buckets?|jars?");
    private static final Pattern SPECIAL_CHEST = tokens(
            "trapped|ender|shulker|lootr|loot|locked|reinforced|personal|private|nether_brick|prismarine|purpur|"
                    + "iron|gold|copper|diamond|obsidian|crystal|boat|minecart|mimic|crate|backpacks?");
    private static final Pattern SPECIAL_BARREL = tokens(
            "fermentation|fermenting|cannon|gun|keg|reinforced|locked|lootr|loot|iron|steel");
    private static final Pattern SPECIAL_BOOKSHELF = tokens("chiseled|backpacks?|decorative|mini");
    private static final Pattern PANE = tokens("panes?");
    private static final Pattern GLASS_OTHER = tokens("bottles?|shards?|dust|doors?|trapdoors?|stairs?|slabs?|walls?|roofs?");
    private static final Pattern STRING_OTHER = tokens("blocks?|bundles?|sheets?|ropes?|ball|lights?");
    private static final Pattern FEATHER_OTHER = tokens("blocks?|bundles?|fans?|patterns?|quills?");
    private static final Pattern BONE_OTHER = tokens("blocks?|meal|dust|fossils?|fragments?|shards?|skeleton|skulls?");
    private static final Pattern LEATHER_OTHER = tokens("blocks?|bonded|armor|boots|helmets?|leggings?|chestplates?|strips?|scraps?");
    private static final Pattern SLIME_OTHER = tokens("blocks?|boots|slings?|buckets?");
    private static final Pattern ROPE_OTHER = tokens("blocks?|coils?|knots?|ladders?|bridges?");
    private static final Pattern WOOL_OTHER = tokens("reinforced|carpets?|beds?|banners?|concrete|yarn");

    private MaterialForms() {}

    static boolean includes(IngredientCategory category) {
        return CATEGORIES.contains(category);
    }

    static IngredientClassifier.Match classify(ItemInfo item, Set<String> tags, TagIndex index) {
        Names names = new Names(item.id(), item);
        String deepslateTag = tags.stream().filter(MaterialForms::isDeepslateTag).findFirst().orElse(null);
        if (deepslateTag != null && validForm(DEEPSLATE, names) && !names.any(STONE_FINISH)) {
            return new IngredientClassifier.Match(DEEPSLATE, 0.97, "Item in #" + deepslateTag);
        }
        for (IngredientCategory category : CATEGORIES) {
            String tag = category.matchingTag(tags);
            if (category == DEEPSLATE && !names.any(DEEPSLATE_NAME)) {
                tag = null;
            }
            if (tag == null && !recognizedName(category, names, index, tags)) {
                continue;
            }
            if (!validForm(category, names) || (isStone(category) && names.any(STONE_FINISH))) {
                continue;
            }
            if (category == IngredientCategory.PUMPKIN
                    && (tags.contains("chipped:pumpkin") || tags.contains("chipped:carved_pumpkin"))) {
                continue;
            }
            if (tag != null) {
                return new IngredientClassifier.Match(category, 0.97, "Item in #" + tag);
            }
            return new IngredientClassifier.Match(category, 0.94, "Item name and form match " + category.id());
        }
        return null;
    }

    static boolean keepsSeparateFromProduce(String id) {
        String name = ItemNames.basename(id);
        return MELON.matcher(name).matches() || PUMPKIN_TOKEN.matcher(name).find();
    }

    static boolean validTaggedForm(IngredientCategory category, String id, ItemInfo item, Set<String> tags) {
        Names names = new Names(id, item);
        return validForm(category, names) && switch (category) {
            case DEEPSLATE -> names.any(DEEPSLATE_NAME) || tags.stream().anyMatch(MaterialForms::isDeepslateTag);
            case STONE -> tags.stream().noneMatch(MaterialForms::isDeepslateTag);
            default -> true;
        };
    }

    private static boolean isDeepslateTag(String tag) {
        return tag.equals("c:deepslates") || tag.startsWith("c:deepslates/");
    }

    private static boolean isStone(IngredientCategory category) {
        return category == STONE || category == COBBLESTONE || category == SANDSTONE || category == DEEPSLATE;
    }

    private static boolean validForm(IngredientCategory category, Names names) {
        return switch (category) {
            case STONE -> names.block() && !names.any(STONE_SHAPE) && !names.any(NON_RAW_STONE);
            case COBBLESTONE -> names.block() && !names.any(STONE_SHAPE) && !names.any(SANDSTONE_OR_DEEPSLATE)
                    && !names.id().equals("stone");
            case SANDSTONE -> names.block() && !names.any(STONE_SHAPE) && !names.any(COBBLE_OR_DEEPSLATE)
                    && !names.id().equals("stone");
            case DEEPSLATE -> names.block() && !names.any(STONE_SHAPE) && !names.id().equals("stone");
            case BRICK -> names.loose() && !names.any(BRICK_VARIANT);
            case PUMPKIN -> names.block() && !names.any(PUMPKIN_OTHER);
            case MELON_SLICE -> names.loose() && !names.any(MELON_OTHER);
            case HONEY_BOTTLE -> names.loose() && !names.any(NOT_BOTTLED_HONEY);
            case HONEYCOMB -> names.loose() && !names.any(NOT_HONEYCOMB);
            case GLASS -> names.block() && !names.any(PANE) && !names.any(GLASS_OTHER);
            case GLASS_PANE -> names.block() && !names.any(GLASS_OTHER)
                    && (names.any(PANE) || !names.id().endsWith("_glass") && !names.id().equals("glass"));
            case WOOL -> names.block() && !names.any(WOOL_OTHER);
            case LEATHER -> names.loose() && !names.any(LEATHER_OTHER);
            case WOODEN_CHEST -> names.block() && !names.any(SPECIAL_CHEST);
            case WOODEN_BARREL -> names.block() && !names.any(SPECIAL_BARREL);
            case BOOKSHELF -> names.block() && !names.any(SPECIAL_BOOKSHELF);
            case SLIMEBALL -> names.loose() && !names.any(SLIME_OTHER);
            case STRING -> names.loose() && !names.any(STRING_OTHER);
            case FEATHER -> names.loose() && !names.any(FEATHER_OTHER);
            case BONE -> names.loose() && !names.any(BONE_OTHER);
            // Ropes can be climbable block items as well as loose items.
            case ROPE -> !names.any(ROPE_OTHER);
            default -> false;
        };
    }

    private static boolean recognizedName(IngredientCategory category, Names names, TagIndex index,
            Set<String> tags) {
        String name = names.id();
        return switch (category) {
            case STONE -> name.equals("stone");
            case COBBLESTONE -> name.equals("cobblestone")
                    || (COBBLE_FAMILY.matcher(name).matches()
                            && (index.itemIds().contains(names.sibling("_cobblestone", "")) || isUtilityStone(tags)));
            case SANDSTONE -> name.equals("sandstone");
            case DEEPSLATE -> name.equals("deepslate") || name.equals("cobbled_deepslate")
                    || (name.endsWith("_deepslate") && hasStoneFamilyEvidence(names, index));
            case BRICK -> names.hasMetadata() && LOOSE_BRICK.matcher(name).matches();
            case PUMPKIN -> PUMPKIN.matcher(name).matches();
            case MELON_SLICE -> MELON.matcher(name).matches();
            case HONEY_BOTTLE -> BOTTLED_HONEY.matcher(name).matches();
            case HONEYCOMB -> HONEYCOMB_ITEM.matcher(name).matches();
            default -> false;
        };
    }

    private static boolean hasStoneFamilyEvidence(Names names, TagIndex index) {
        Set<String> stoneTags = index.tags(names.sibling("_deepslate", "_stone"));
        Set<String> cobblestoneTags = index.tags(names.sibling("_deepslate", "_cobblestone"));
        return STONE.matchingTag(stoneTags) != null || COBBLESTONE.matchingTag(cobblestoneTags) != null
                || isUtilityStone(cobblestoneTags);
    }

    private static boolean isUtilityStone(Set<String> tags) {
        return tags.contains("minecraft:stone_crafting_materials") || tags.contains("minecraft:stone_tool_materials");
    }

    static String tag(IngredientCategory category, String namespace, String item) {
        if (category == DEEPSLATE && !"c".equals(namespace) && isCobbled(item)) {
            return "minecraft:stone_crafting_materials";
        }
        return category.tag(namespace);
    }

    static boolean isCobbled(String id) {
        return ItemNames.basename(id).contains("cobbled_deepslate");
    }

    private record Names(String resourceId, String id, String display, ItemInfo item) {
        Names(String id, ItemInfo item) {
            this(id, ItemNames.basename(id), item == null ? "" : ItemNames.normalize(item.displayName()), item);
        }

        boolean any(Pattern pattern) {
            return pattern.matcher(id).find() || pattern.matcher(display).find();
        }

        boolean block() {
            return item == null || item.isBlockItem();
        }

        boolean loose() {
            return item == null || !item.isBlockItem();
        }

        boolean hasMetadata() {
            return item != null;
        }

        String sibling(String suffix, String siblingSuffix) {
            return resourceId.substring(0, resourceId.length() - suffix.length()) + siblingSuffix;
        }
    }
}
