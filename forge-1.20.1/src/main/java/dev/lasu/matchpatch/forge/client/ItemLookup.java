package dev.lasu.matchpatch.forge.client;

import dev.lasu.matchpatch.core.analyze.AuditReport;
import net.minecraft.Util;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Resolves item IDs and #tags to stacks. Rebuilt with each payload because a reload can change the tags. */
final class ItemLookup {
    private static final long CYCLE_MS = 1000;

    private final Map<String, ItemStack> stacks = new HashMap<>();
    private final Map<String, List<ItemStack>> tags = new HashMap<>();
    /** Items that the suggested fixes would add, which also covers tags that do not exist yet. */
    private final Map<String, Set<String>> suggested = new HashMap<>();

    ItemLookup(AuditReport report) {
        report.duplicateGroups().forEach(group -> suggest(group.suggestedTag(), StagedChanges.itemIds(group)));
        report.untaggedLookalikes().forEach(finding -> suggest(finding.suggestedTag(), List.of(finding.itemId())));
    }

    private void suggest(String tag, Collection<String> items) {
        suggested.computeIfAbsent(StagedChanges.plainTag(tag), key -> new LinkedHashSet<>()).addAll(items);
    }

    /** Returns an empty stack for unknown items. */
    ItemStack stack(String id) {
        return stacks.computeIfAbsent(id, key -> {
            ResourceLocation location = ResourceLocation.tryParse(key);
            return location == null ? ItemStack.EMPTY : BuiltInRegistries.ITEM.getOptional(location)
                    .map(item -> item.getDefaultInstance()).orElse(ItemStack.EMPTY);
        });
    }

    String name(String id) {
        ItemStack stack = stack(id);
        return stack.isEmpty() ? id : stack.getHoverName().getString();
    }

    private List<ItemStack> members(String tag) {
        return tags.computeIfAbsent(StagedChanges.plainTag(tag), key -> {
            var result = new ArrayList<ItemStack>();
            ResourceLocation location = ResourceLocation.tryParse(key);
            if (location != null) {
                BuiltInRegistries.ITEM.getTag(TagKey.create(Registries.ITEM, location))
                        .ifPresent(holders -> holders.forEach(holder -> result.add(holder.value().getDefaultInstance())));
            }
            for (String id : suggested.getOrDefault(key, Set.of())) {
                ItemStack stack = stack(id);
                if (!stack.isEmpty() && result.stream().noneMatch(member -> member.is(stack.getItem()))) {
                    result.add(stack);
                }
            }
            result.removeIf(ItemStack::isEmpty);
            return result;
        });
    }

    /** Shows each candidate item and #tag member for one second, like JEI. */
    ItemStack cycle(List<String> candidates) {
        var options = new ArrayList<ItemStack>();
        for (String candidate : candidates) {
            if (candidate.startsWith("#")) {
                options.addAll(members(candidate));
            } else if (!stack(candidate).isEmpty()) {
                options.add(stack(candidate));
            }
        }
        if (options.isEmpty()) {
            return candidates.isEmpty() ? ItemStack.EMPTY : new ItemStack(Items.BARRIER);
        }
        return options.get((int) (Util.getMillis() / CYCLE_MS % options.size()));
    }
}
