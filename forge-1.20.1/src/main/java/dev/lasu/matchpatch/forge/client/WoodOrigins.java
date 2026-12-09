package dev.lasu.matchpatch.forge.client;

import java.util.Map;

/** Maps Every Compat names to decor mods. */
final class WoodOrigins {
    /** Every Compat module ids that name a decor mod differently, matching WoodMatrixDetector's credit. */
    private static final Map<String, String> EVERY_COMP_MODULES = Map.ofEntries(
            Map.entry("af", "another_furniture"), Map.entry("db", "decorative_blocks"), Map.entry("q", "quark"),
            Map.entry("fd", "farmersdelight"), Map.entry("hc", "handcrafted"), Map.entry("mcd", "mcwdoors"),
            Map.entry("mcw", "mcwwindows"), Map.entry("mcb", "mcwbridges"), Map.entry("mcfur", "mcwfurnitures"),
            Map.entry("mcr", "mcwroofs"), Map.entry("mct", "mcwtrpdoors"), Map.entry("mcfn", "mcwfences"),
            Map.entry("mcs", "mcwstairs"), Map.entry("sd", "storagedrawers"), Map.entry("sup", "supplementaries"),
            Map.entry("ap", "architects_palette"), Map.entry("tw", "twigs"), Map.entry("c", "create"));

    /** The decor mod that an Every Compat entry or module belongs to, e.g. mcfur -> mcwfurnitures. */
    static String decorMod(String module) {
        return EVERY_COMP_MODULES.getOrDefault(module, module);
    }

    static String path(String id) {
        return id.substring(id.indexOf(':') + 1);
    }
}
