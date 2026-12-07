package dev.lasu.matchpatch.core.analyze;

import dev.lasu.matchpatch.core.model.RegistrySnapshot;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

public final class BrokenTagDetector {
    private static final int SAMPLE_SIZE = 5;
    private static final Map<String, List<String>> RENAMED = Map.ofEntries(
            Map.entry("raw_fishes", List.of("foods/raw_fish")),
            Map.entry("cooked_fishes", List.of("foods/cooked_fish")),
            Map.entry("raw_beef", List.of("foods/raw_beef")),
            Map.entry("raw_chicken", List.of("foods/raw_chicken")),
            Map.entry("raw_mutton", List.of("foods/raw_mutton")),
            Map.entry("raw_pork", List.of("foods/raw_pork")),
            Map.entry("cooked_beef", List.of("foods/cooked_beef")),
            Map.entry("cooked_chicken", List.of("foods/cooked_chicken")),
            Map.entry("cooked_mutton", List.of("foods/cooked_mutton")),
            Map.entry("cooked_pork", List.of("foods/cooked_pork")),
            Map.entry("milk", List.of("foods/milk", "buckets/milk", "drinks/milk")),
            Map.entry("stone", List.of("stones")),
            Map.entry("cobblestone", List.of("cobblestones")),
            Map.entry("sandstone", List.of("sandstones")),
            Map.entry("glass", List.of("glass_blocks")),
            Map.entry("berries", List.of("foods/berry")),
            Map.entry("fruits", List.of("foods/fruit")),
            Map.entry("vegetables", List.of("foods/vegetable")),
            Map.entry("flour", List.of("flours")),
            Map.entry("cheese", List.of("foods/cheese")),
            Map.entry("dough", List.of("foods/dough")),
            Map.entry("leather", List.of("leathers")),
            Map.entry("rods/wooden", List.of("wood_sticks")),
            Map.entry("slimeballs", List.of("slime_balls")),
            Map.entry("string", List.of("strings"))
    );

    private BrokenTagDetector() {}

    public static List<BrokenTagFinding> detect(RegistrySnapshot snapshot) {
        return detect(snapshot, new TagIndex(snapshot));
    }

    static List<BrokenTagFinding> detect(RegistrySnapshot snapshot, TagIndex index) {
        Map<String, Set<String>> references = new TreeMap<>();
        for (var recipe : snapshot.recipes()) {
            for (var ingredient : recipe.ingredients()) {
                if ("tag".equals(ingredient.kind()) && ingredient.value() != null && !ingredient.value().isBlank()) {
                    String tag = ingredient.value().startsWith("#") ? ingredient.value().substring(1) : ingredient.value();
                    if (!tag.contains(":")) {
                        tag = "minecraft:" + tag;
                    }
                    references.computeIfAbsent(tag, ignored -> new TreeSet<>()).add(recipe.id());
                }
            }
        }

        List<BrokenTagFinding> findings = new ArrayList<>();
        references.forEach((tag, recipes) -> {
            boolean empty = index.members(tag).isEmpty();
            String bridge = counterpart(tag, snapshot.tagNamespace()).stream()
                    .filter(candidate -> !index.members(candidate).isEmpty() && !index.dependsOn(candidate, tag))
                    .filter(candidate -> !index.members(tag).containsAll(index.members(candidate)))
                    .findFirst().orElse(null);
            List<String> samples = recipes.stream().limit(SAMPLE_SIZE).toList();
            if (bridge != null) {
                String reason = "The recipe tag uses a different namespace. Bridging it adds members from #" + bridge + ".";
                findings.add(new BrokenTagFinding("split_namespace:" + tag, tag, "split_namespace",
                        recipes.size(), samples, "#" + bridge, index.members(bridge).size(), reason));
            } else if (empty) {
                findings.add(new BrokenTagFinding("empty_tag:" + tag, tag, "empty_tag", recipes.size(), samples,
                        null, 0, "The snapshot resolves no items for this ingredient tag."));
            }
        });
        return List.copyOf(findings);
    }

    private static List<String> counterpart(String tag, String targetNamespace) {
        String source = ItemNames.namespace(tag);
        String path = ItemNames.path(tag);
        if ("forge".equals(source) && "c".equals(targetNamespace)) {
            return RENAMED.getOrDefault(path, List.of(path)).stream().map(p -> "c:" + p).toList();
        }
        if ("c".equals(source) && "forge".equals(targetNamespace)) {
            String forgePath = RENAMED.entrySet().stream().filter(entry -> entry.getValue().contains(path))
                    .map(Map.Entry::getKey).findFirst().orElse(path);
            return List.of("forge:" + forgePath);
        }
        return List.of();
    }
}
