package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.ItemInfo;
import java.util.regex.Pattern;

record ConventionalMaterialForm(String family, String material) {
    private static final Pattern SUFFIX = Pattern.compile("([a-z0-9]+(?:_[a-z0-9]+)*)_(ingot|nugget|dust|plate|rod|gear|gem|ore|block)");
    private static final Pattern MATERIAL = Pattern.compile("[a-z0-9]+(?:_[a-z0-9]+)*");

    static ConventionalMaterialForm detect(ItemInfo item, TagIndex index) {
        if (item.isFood()) {
            return null;
        }
        String id = item.id();
        String name = ItemNames.basename(id);
        var suffix = SUFFIX.matcher(name);
        if (suffix.matches()) {
            String material = suffix.group(1);
            String form = suffix.group(2);
            boolean block = form.equals("ore") || form.equals("block");
            if (block != item.isBlockItem()) {
                return null;
            }
            if (form.equals("ore")) {
                material = material.replaceFirst("^deepslate_", "");
            }
            if (form.equals("block")) {
                return hasSibling(id, material, index, "ingot", "gem", "")
                        ? new ConventionalMaterialForm("storage_blocks", material) : null;
            }
            return new ConventionalMaterialForm(form + "s", material);
        }
        if (name.startsWith("raw_") && !item.isBlockItem()) {
            String material = name.substring(4);
            var form = new ConventionalMaterialForm("raw_materials", material);
            if (MATERIAL.matcher(material).matches() && (hasSibling(id, material, index, "ingot", "ore")
                    || !index.members(form.tag("forge")).isEmpty() || !index.members(form.tag("c")).isEmpty())) {
                return form;
            }
        }
        return null;
    }

    private static boolean hasSibling(String id, String material, TagIndex index, String... suffixes) {
        String basename = ItemNames.basename(id);
        String directory = id.substring(0, id.length() - basename.length());
        String namespace = ItemNames.namespace(id) + ":";
        for (String suffix : suffixes) {
            String sibling = suffix.isEmpty() ? material : material + "_" + suffix;
            if (index.itemIds().contains(directory + sibling) || index.itemIds().contains(namespace + sibling)) {
                return true;
            }
        }
        return false;
    }

    String tag(String namespace) {
        return namespace + ":" + path();
    }

    String path() {
        return family + "/" + material;
    }

    String name() {
        String suffix = family.substring(0, family.length() - 1);
        return switch (family) {
            case "raw_materials" -> "raw_" + material;
            case "storage_blocks" -> material + "_block";
            default -> material + "_" + suffix;
        };
    }
}
