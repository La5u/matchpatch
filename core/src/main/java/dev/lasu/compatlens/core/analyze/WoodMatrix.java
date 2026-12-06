package dev.lasu.compatlens.core.analyze;

import java.util.List;
import java.util.Map;

public record WoodMatrix(
        List<WoodSet> woodSets,
        List<DecorMod> decorMods,
        Map<String, Map<String, Integer>> coverage
) {
    public record WoodSet(String woodId, String modId, String name, String plankId) {}

    public record DecorMod(String modId, String name) {}
}
