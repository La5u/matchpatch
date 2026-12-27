package dev.lasu.matchpatch.core.export;

import com.google.gson.JsonObject;
import dev.lasu.matchpatch.core.model.RecipeFluids;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;

/** Recheck the real resource, including predicate constraints, for UI requests and imported projects alike. */
final class FluidEditor {
    private FluidEditor() {}

    static void apply(JsonObject recipe, String type, PatchPlan.FluidEdit edit, RegistrySnapshot snapshot) {
        var stack = RecipeFluids.read(recipe, type).stream()
                .filter(s -> s.output() == edit.output() && s.slot() == edit.slot() && s.editable())
                .findFirst().orElseThrow(() -> new IllegalArgumentException(edit.label() + " is not editable"));
        if (!stack.selector().equals(edit.from()) || stack.amount() != edit.originalAmount()) {
            throw new IllegalArgumentException(edit.label() + " changed. Reopen the recipe.");
        }
        if (!snapshot.fluids().contains(edit.to())) {
            throw new IllegalArgumentException("Unknown fluid or empty fluid tag " + edit.to());
        }
        if (!RecipeFluids.matchesFormat(recipe, stack, snapshot.mcVersion(), snapshot.loader())) {
            throw new IllegalArgumentException("Unrecognized " + type + " fluid format for this loader");
        }
        var target = RecipeFluids.target(recipe, stack);
        boolean modern = "neoforge".equals(snapshot.loader());
        target.addProperty("amount", edit.amount());
        if (edit.from().equals(edit.to())) return;
        if (edit.output()) {
            target.addProperty(modern ? "id" : "fluid", edit.to());
            return;
        }
        boolean tag = edit.to().startsWith("#");
        if (!RecipeFluids.create(type)) {
            target.remove("fluid");
            target.remove("tag");
            target.addProperty(tag ? "tag" : "fluid", tag ? edit.to().substring(1) : edit.to());
            return;
        }
        target.remove("fluid");
        target.remove(modern ? "tag" : "fluidTag");
        if (modern) target.addProperty("type", tag ? "neoforge:tag" : "neoforge:single");
        if (tag) {
            target.remove("nbt"); // The reader only allows an empty compound here.
            target.addProperty(modern ? "tag" : "fluidTag", edit.to().substring(1));
        } else {
            target.addProperty("fluid", edit.to());
            if (!modern && !target.has("nbt")) target.add("nbt", new JsonObject());
        }
    }
}
