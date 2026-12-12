package dev.lasu.matchpatch.smoketest;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Black-box headless GameTest smoke harness for Match & Patch on Fabric 26.2.
 *
 * <p>Verifies mod loading, exact read-only /mp and /matchpatch command registration without any
 * mutation commands, operator vs. lower permission gating, meaningful output across all alpha
 * commands (status, scan, diagnose item/recipe/#tag, trace, sources, conflicts, matrix, and
 * /matchpatch alias), and zero world/config/.matchpatch writes.
 */
public final class MatchPatchSmokeGameTest {
    private static final Logger LOGGER = LoggerFactory.getLogger("matchpatch_smoketest");
    private static final int SETTLE_TICKS = 3;
    private static final long WAIT_SLEEP_MS = 10L;

    private static final Set<String> REQUIRED_SUBCOMMANDS = Set.of(
            "status", "scan", "diagnose", "trace", "sources", "conflicts", "matrix"
    );

    private static final Set<String> FORBIDDEN_MUTATION_SUBCOMMANDS = Set.of(
            "apply", "patch", "fix", "generate", "export", "write", "save",
            "reload", "reset", "revert", "rollback", "undo", "clean", "delete",
            "remove", "prune", "enable", "disable", "install", "uninstall",
            "sync", "auto", "dump", "report"
    );

    private static final List<String> GLOBAL_ERROR_MARKERS = List.of(
            "unknown or incomplete command",
            "incorrect argument for command",
            "an unexpected error occurred",
            "unknown audit command",
            "match & patch is busy",
            "match & patch is shutting down",
            "nullpointerexception",
            "illegalstateexception",
            "illegalargumentexception",
            "no exact match",
            "no recipe, item, or #tag found",
            "usage: /mp"
    );

    private static final List<String> GLOBAL_DISK_WRITE_MARKERS = List.of(
            ".matchpatch/",
            "saved to",
            "wrote report"
    );

    @GameTest(maxTicks = 20000)
    public void smokeMatchPatchCommands(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        long timeoutSeconds = Long.getLong("matchpatch.smoketest.timeoutSeconds", 60L);
        Path summaryPath = Path.of(System.getProperty("matchpatch.smoketest.summary", "smoke-summary.txt"));

        List<String> summaryLines = new ArrayList<>();
        summaryLines.add("# Match & Patch Fabric 26.2 Headless Smoke Test");

        // 1. Verify Match & Patch production mod is loaded.
        Optional<ModContainer> mod = FabricLoader.getInstance().getModContainer("matchpatch");
        if (mod.isEmpty()) {
            failWithSummary(helper, summaryPath, summaryLines,
                    "Mod 'matchpatch' is not loaded. Ensure the production JAR is present in mods/.");
            return;
        }
        String modVersion = mod.get().getMetadata().getVersion().getFriendlyString();
        int totalMods = FabricLoader.getInstance().getAllMods().size();
        summaryLines.add("matchpatch.version=" + modVersion);
        summaryLines.add("loaded.mods=" + totalMods);
        LOGGER.info("Match & Patch {} loaded ({} total Fabric mods)", modVersion, totalMods);

        // 2. Verify /matchpatch and /mp command registration and absence of mutation commands.
        CommandDispatcher<CommandSourceStack> dispatcher = server.getCommands().getDispatcher();
        CommandNode<CommandSourceStack> root = dispatcher.getRoot();
        CommandNode<CommandSourceStack> mpNode = root.getChild("mp");
        CommandNode<CommandSourceStack> matchpatchNode = root.getChild("matchpatch");
        if (mpNode == null) {
            failWithSummary(helper, summaryPath, summaryLines, "Command /mp is not registered.");
            return;
        }
        if (matchpatchNode == null) {
            failWithSummary(helper, summaryPath, summaryLines, "Command /matchpatch is not registered.");
            return;
        }

        Set<String> mpSubcommands = collectSubcommands(mpNode);
        Set<String> matchpatchSubcommands = collectSubcommands(matchpatchNode);
        summaryLines.add("mp.subcommands=" + String.join(",", mpSubcommands));
        summaryLines.add("matchpatch.subcommands=" + String.join(",", matchpatchSubcommands));
        LOGGER.info("Registered /mp subcommands: {}", mpSubcommands);

        String subcommandError = validateSubcommands("/mp", mpSubcommands);
        if (subcommandError != null) {
            failWithSummary(helper, summaryPath, summaryLines, subcommandError);
            return;
        }
        String aliasSubcommandError = validateSubcommands("/matchpatch", matchpatchSubcommands);
        if (aliasSubcommandError != null) {
            failWithSummary(helper, summaryPath, summaryLines, aliasSubcommandError);
            return;
        }
        if (!mpSubcommands.equals(matchpatchSubcommands)) {
            failWithSummary(helper, summaryPath, summaryLines,
                    "Subcommand mismatch between /mp (" + mpSubcommands + ") and /matchpatch (" + matchpatchSubcommands + ").");
            return;
        }

        // 3. Verify operator (gamemaster) vs. lower permission gating.
        CapturingCommandSource capture = new CapturingCommandSource();
        CommandSourceStack gamemasterSource = server.createCommandSourceStack()
                .withPermission(LevelBasedPermissionSet.GAMEMASTER)
                .withSource(capture);
        String permError = verifyPermissions(server, mpNode, matchpatchNode, gamemasterSource, summaryLines);
        if (permError != null) {
            failWithSummary(helper, summaryPath, summaryLines, permError);
            return;
        }

        // 4. Snapshot pre-test state to assert zero mutation and zero .matchpatch writes afterwards.
        int recipesBefore = server.getRecipeManager().getRecipes().size();
        int itemsBefore = BuiltInRegistries.ITEM.keySet().size();
        Path worldRoot = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        Path runDir = Path.of(".").toAbsolutePath().normalize();
        Path datapacksDir = server.getWorldPath(LevelResource.DATAPACK_DIR).toAbsolutePath().normalize();
        Path configDir = FabricLoader.getInstance().getConfigDir().toAbsolutePath().normalize();
        Path worldDotMatchpatch = worldRoot.resolve(".matchpatch");
        Path runDotMatchpatch = runDir.resolve(".matchpatch");
        Map<String, String> datapacksBefore = snapshotTree(datapacksDir);
        Map<String, String> configBefore = snapshotTree(configDir);

        summaryLines.add("recipes.before=" + recipesBefore);
        summaryLines.add("items.before=" + itemsBefore);

        if (Files.exists(worldDotMatchpatch) || Files.exists(runDotMatchpatch)) {
            failWithSummary(helper, summaryPath, summaryLines,
                    "Unexpected .matchpatch directory already exists before running commands.");
            return;
        }

        // 5. Query live server registry as oracle for #minecraft:planks (supports modded packs where
        //    non-vanilla planks sort ahead of minecraft:* and total member count exceeds vanilla).
        TreeSet<String> livePlanksMembers = collectLiveTagItemIds(server, ItemTags.PLANKS);
        if (livePlanksMembers.isEmpty()) {
            failWithSummary(helper, summaryPath, summaryLines,
                    "Live item registry tag #minecraft:planks is unexpectedly empty.");
            return;
        }
        int actualPlanksCount = livePlanksMembers.size();
        String actualFirstPlanksMember = livePlanksMembers.first();
        String expectedPlanksCountText = "resolved items: " + actualPlanksCount;
        String expectedFirstPlanksMemberLower = actualFirstPlanksMember.toLowerCase(Locale.ROOT);
        Pattern planksCountPattern = Pattern.compile("\\bresolved items:\\s+" + actualPlanksCount + "(?!\\d)");
        Pattern planksFirstMemberPattern = Pattern.compile(
                "(?<![a-z0-9_.:/-])" + Pattern.quote(expectedFirstPlanksMemberLower) + "(?![a-z0-9_.:/-])"
        );
        summaryLines.add("oracle.tag.planks.count=" + actualPlanksCount);
        summaryLines.add("oracle.tag.planks.first=" + actualFirstPlanksMember);
        LOGGER.info("Live #minecraft:planks oracle: count={}, first={}", actualPlanksCount, actualFirstPlanksMember);

        // 6. Build read-only black-box command sequence covering all alpha commands and /matchpatch alias.
        List<CommandStep> steps = List.of(
                new CommandStep(
                        "mp status",
                        "mp_status",
                        List.of("match & patch", "read-only", "scanned", "mods", "items", "recipes", "health score", "/100", "commands:"),
                        List.of(),
                        List.of(),
                        List.of()
                ),
                new CommandStep(
                        "matchpatch status",
                        "matchpatch_status",
                        List.of("match & patch", "read-only", "scanned", "mods", "items", "recipes", "health score", "/100"),
                        List.of(),
                        List.of(),
                        List.of()
                ),
                new CommandStep(
                        "mp scan",
                        "mp_scan",
                        List.of("match & patch", "read-only", "scanned", " in ", " ms", "health score"),
                        List.of(),
                        List.of(),
                        List.of()
                ),
                new CommandStep(
                        "mp diagnose minecraft:cake",
                        "mp_diagnose_cake",
                        List.of("recipe minecraft:cake", "type:", "result:", "1 x minecraft:cake", "ingredients:", "item minecraft:cake", "produced by"),
                        List.of("minecraft:wheat", "minecraft:sugar", "minecraft:egg", "minecraft:milk_bucket"),
                        List.of(),
                        List.of()
                ),
                new CommandStep(
                        "mp diagnose #minecraft:planks",
                        "mp_diagnose_tag_planks",
                        List.of("tag #minecraft:planks", expectedPlanksCountText, "members:", expectedFirstPlanksMemberLower, "used by", "recipe"),
                        List.of(),
                        List.of("resolved items: 0", "used by 0 recipes"),
                        List.of(planksCountPattern, planksFirstMemberPattern)
                ),
                new CommandStep(
                        "matchpatch diagnose #minecraft:planks",
                        "matchpatch_diagnose_tag_planks",
                        List.of("tag #minecraft:planks", expectedPlanksCountText, "members:", expectedFirstPlanksMemberLower, "used by", "recipe"),
                        List.of(),
                        List.of("resolved items: 0", "used by 0 recipes"),
                        List.of(planksCountPattern, planksFirstMemberPattern)
                ),
                new CommandStep(
                        "mp trace minecraft:crafting_table",
                        "mp_trace_crafting_table",
                        List.of("recipe trace for minecraft:crafting_table", "fabric 26.2", "recipes scanned", "minecraft:crafting_table", "#minecraft:planks"),
                        List.of(),
                        List.of(),
                        List.of()
                ),
                new CommandStep(
                        "mp sources",
                        "mp_sources",
                        List.of("possible missing acquisition routes", "fabric 26.2", "recipes scanned", "[empty ingredient tags]"),
                        List.of(),
                        List.of(),
                        List.of()
                ),
                new CommandStep(
                        "mp conflicts",
                        "mp_conflicts",
                        List.of(),
                        List.of("no recipe collisions detected", "recipe collisions:"),
                        List.of(),
                        List.of()
                ),
                new CommandStep(
                        "mp conflicts minecraft",
                        "mp_conflicts_filter",
                        List.of(),
                        List.of("no recipe collisions matching 'minecraft'", "recipe collisions matching 'minecraft':"),
                        List.of(),
                        List.of()
                ),
                new CommandStep(
                        "mp matrix",
                        "mp_matrix",
                        List.of("mod interaction matrix", "fabric 26.2", "recipes scanned"),
                        List.of(),
                        List.of(),
                        List.of()
                )
        );

        // 7. Execute commands one by one using a tick-driven state machine so async worker
        //    threads can safely submit tasks back onto the server thread without deadlocking.
        RunnerState state = new RunnerState(steps, timeoutSeconds);

        helper.onEachTick(() -> {
            if (state.done) {
                return;
            }
            try {
                if (!state.dispatched) {
                    CommandStep step = state.currentStep();
                    capture.clear();
                    state.stepStartNanos = System.nanoTime();
                    state.firstMessageTick = -1L;
                    state.dispatched = true;
                    LOGGER.info("Dispatching '/{}'", step.command);
                    server.getCommands().performPrefixedCommand(gamemasterSource, "/" + step.command);
                    if (capture.hasMessages()) {
                        state.firstMessageTick = helper.getTick();
                    }
                    return;
                }

                if (capture.hasMessages()) {
                    if (state.firstMessageTick < 0L) {
                        state.firstMessageTick = helper.getTick();
                    }
                    if (helper.getTick() - state.firstMessageTick < SETTLE_TICKS) {
                        return;
                    }

                    CommandStep step = state.currentStep();
                    List<String> lines = capture.snapshot();
                    String combined = String.join("\n", lines).trim();
                    long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - state.stepStartNanos);

                    String validationError = validateOutput(step, combined);
                    if (validationError != null) {
                        state.done = true;
                        failWithSummary(helper, summaryPath, summaryLines,
                                "Command '/" + step.command + "' failed validation: " + validationError
                                        + " | output=" + truncate(combined, 350));
                        return;
                    }

                    summaryLines.add("cmd." + step.label + ".ok=true");
                    summaryLines.add("cmd." + step.label + ".elapsedMs=" + elapsedMs);
                    summaryLines.add("cmd." + step.label + ".output=" + singleLine(combined, 240));
                    LOGGER.info("Verified '/{}' in {} ms: {}", step.command, elapsedMs, singleLine(combined, 160));

                    state.stepIndex++;
                    state.dispatched = false;

                    if (state.stepIndex >= state.steps.size()) {
                        state.done = true;
                        verifyNoMutationAndFinish(
                                helper, server, summaryPath, summaryLines,
                                recipesBefore, itemsBefore,
                                datapacksDir, datapacksBefore,
                                configDir, configBefore,
                                worldDotMatchpatch, runDotMatchpatch
                        );
                    }
                    return;
                }

                // Still waiting for async worker response: enforce wall-clock timeout and yield briefly
                // so GameTestServer does not burn through maxTicks while the worker thread executes.
                long elapsedSeconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - state.stepStartNanos);
                if (elapsedSeconds >= state.timeoutSeconds) {
                    state.done = true;
                    failWithSummary(helper, summaryPath, summaryLines,
                            "Timed out after " + state.timeoutSeconds + "s waiting for output from '/"
                                    + state.currentStep().command + "'.");
                    return;
                }
                Thread.sleep(WAIT_SLEEP_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                state.done = true;
                failWithSummary(helper, summaryPath, summaryLines, "Interrupted while waiting for command output.");
            } catch (Throwable t) {
                state.done = true;
                LOGGER.error("Smoke test failed with exception", t);
                failWithSummary(helper, summaryPath, summaryLines,
                        "Unexpected exception: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            }
        });
    }

    private static TreeSet<String> collectLiveTagItemIds(MinecraftServer server, TagKey<Item> tagKey) {
        Registry<Item> itemRegistry = server.registryAccess().lookupOrThrow(Registries.ITEM);
        TreeSet<String> ids = new TreeSet<>();
        for (Holder<Item> holder : itemRegistry.getTagOrEmpty(tagKey)) {
            String id = holder.unwrapKey()
                    .map(key -> key.identifier().toString())
                    .orElseGet(() -> {
                        Identifier key = itemRegistry.getKey(holder.value());
                        return key != null ? key.toString() : null;
                    });
            if (id != null && !id.isBlank()) {
                ids.add(id);
            }
        }
        return ids;
    }

    private static Set<String> collectSubcommands(CommandNode<CommandSourceStack> node) {
        CommandNode<CommandSourceStack> effective = node.getRedirect() != null ? node.getRedirect() : node;
        Set<String> subcommands = new TreeSet<>();
        for (CommandNode<CommandSourceStack> child : effective.getChildren()) {
            subcommands.add(child.getName());
        }
        return subcommands;
    }

    private static String validateSubcommands(String rootName, Set<String> subcommands) {
        List<String> missing = new ArrayList<>();
        for (String required : REQUIRED_SUBCOMMANDS) {
            if (!subcommands.contains(required)) {
                missing.add(required);
            }
        }
        if (!missing.isEmpty()) {
            return "Missing required subcommands on " + rootName + ": " + missing + " (found: " + subcommands + ")";
        }

        List<String> forbidden = new ArrayList<>();
        List<String> unexpected = new ArrayList<>();
        for (String sub : subcommands) {
            String lower = sub.toLowerCase(Locale.ROOT);
            if (FORBIDDEN_MUTATION_SUBCOMMANDS.contains(lower)) {
                forbidden.add(sub);
            } else if (!REQUIRED_SUBCOMMANDS.contains(sub)) {
                unexpected.add(sub);
            }
        }
        if (!forbidden.isEmpty()) {
            return "Forbidden mutation subcommand(s) registered on " + rootName + ": " + forbidden;
        }
        if (!unexpected.isEmpty()) {
            return "Unexpected non-alpha subcommand(s) registered on " + rootName + ": " + unexpected;
        }
        return null;
    }

    private static String verifyPermissions(
            MinecraftServer server,
            CommandNode<CommandSourceStack> mpNode,
            CommandNode<CommandSourceStack> matchpatchNode,
            CommandSourceStack gamemasterSource,
            List<String> summaryLines
    ) {
        if (!mpNode.canUse(gamemasterSource) || !matchpatchNode.canUse(gamemasterSource)) {
            return "Operator (LEVEL_GAMEMASTERS) source cannot use /mp or /matchpatch.";
        }

        CapturingCommandSource deniedCapture = new CapturingCommandSource();
        Map<String, PermissionSet> lowerLevels = Map.of(
                "NO_PERMISSIONS", PermissionSet.NO_PERMISSIONS,
                "ALL", LevelBasedPermissionSet.ALL,
                "MODERATOR", LevelBasedPermissionSet.MODERATOR
        );
        for (Map.Entry<String, PermissionSet> entry : lowerLevels.entrySet()) {
            CommandSourceStack lowSource = server.createCommandSourceStack()
                    .withPermission(entry.getValue())
                    .withSource(deniedCapture);
            if (mpNode.canUse(lowSource)) {
                return "Lower-permission source (" + entry.getKey() + ") unexpectedly allowed on /mp.";
            }
            if (matchpatchNode.canUse(lowSource)) {
                return "Lower-permission source (" + entry.getKey() + ") unexpectedly allowed on /matchpatch.";
            }
        }

        // Also verify dispatching /mp status and /matchpatch status as MODERATOR is rejected.
        CommandSourceStack modSource = server.createCommandSourceStack()
                .withPermission(LevelBasedPermissionSet.MODERATOR)
                .withSource(deniedCapture);
        for (String cmd : List.of("/mp status", "/matchpatch status")) {
            deniedCapture.clear();
            server.getCommands().performPrefixedCommand(modSource, cmd);
            String response = String.join("\n", deniedCapture.snapshot()).toLowerCase(Locale.ROOT);
            if (response.contains("match & patch") || response.contains("health score") || response.contains("scanned")) {
                return "Lower-permission dispatch of '" + cmd + "' unexpectedly returned diagnostic output: "
                        + truncate(response, 200);
            }
        }

        summaryLines.add("permissions.check=GAMEMASTER_ONLY");
        LOGGER.info("Verified /mp and /matchpatch require operator (GAMEMASTER) permissions");
        return null;
    }

    private static void verifyNoMutationAndFinish(
            GameTestHelper helper,
            MinecraftServer server,
            Path summaryPath,
            List<String> summaryLines,
            int recipesBefore,
            int itemsBefore,
            Path datapacksDir,
            Map<String, String> datapacksBefore,
            Path configDir,
            Map<String, String> configBefore,
            Path worldDotMatchpatch,
            Path runDotMatchpatch
    ) {
        int recipesAfter = server.getRecipeManager().getRecipes().size();
        int itemsAfter = BuiltInRegistries.ITEM.keySet().size();
        Map<String, String> datapacksAfter = snapshotTree(datapacksDir);
        Map<String, String> configAfter = snapshotTree(configDir);

        summaryLines.add("recipes.after=" + recipesAfter);
        summaryLines.add("items.after=" + itemsAfter);

        if (recipesAfter != recipesBefore) {
            failWithSummary(helper, summaryPath, summaryLines,
                    "Recipe count mutated during read-only commands: before=" + recipesBefore + " after=" + recipesAfter);
            return;
        }
        if (itemsAfter != itemsBefore) {
            failWithSummary(helper, summaryPath, summaryLines,
                    "Item registry count mutated during read-only commands: before=" + itemsBefore + " after=" + itemsAfter);
            return;
        }
        if (!datapacksAfter.equals(datapacksBefore)) {
            failWithSummary(helper, summaryPath, summaryLines,
                    "World datapacks directory mutated during read-only commands: before=" + datapacksBefore + " after=" + datapacksAfter);
            return;
        }
        if (!configAfter.equals(configBefore)) {
            failWithSummary(helper, summaryPath, summaryLines,
                    "Config directory mutated during read-only commands: before=" + configBefore + " after=" + configAfter);
            return;
        }
        if (Files.exists(worldDotMatchpatch)) {
            failWithSummary(helper, summaryPath, summaryLines,
                    "Read-only commands created .matchpatch directory under world root: " + worldDotMatchpatch);
            return;
        }
        if (Files.exists(runDotMatchpatch)) {
            failWithSummary(helper, summaryPath, summaryLines,
                    "Read-only commands created .matchpatch directory under run directory: " + runDotMatchpatch);
            return;
        }

        summaryLines.add("dotmatchpatch.writes=NONE");
        summaryLines.add("mutation.check=CLEAN");
        summaryLines.add("result=PASS");
        writeSummary(summaryPath, summaryLines);
        LOGGER.info("Match & Patch Fabric 26.2 smoke test PASSED");
        helper.succeed();
    }

    private static String validateOutput(CommandStep step, String output) {
        if (output.isBlank()) {
            return "Empty command output";
        }
        String lower = output.toLowerCase(Locale.ROOT);
        for (String bad : GLOBAL_ERROR_MARKERS) {
            if (lower.contains(bad)) {
                return "Output indicates command failure ('" + bad + "')";
            }
        }
        for (String diskMarker : GLOBAL_DISK_WRITE_MARKERS) {
            if (lower.contains(diskMarker)) {
                return "Read-only command output unexpectedly mentions disk write ('" + diskMarker + "')";
            }
        }
        for (String forbidden : step.forbiddenSubstrings) {
            if (lower.contains(forbidden)) {
                return "Output contains forbidden substring '" + forbidden + "'";
            }
        }
        for (String required : step.requiredAll) {
            if (!lower.contains(required)) {
                return "Output missing required text '" + required + "'";
            }
        }
        if (!step.requiredAny.isEmpty()) {
            boolean matchedAny = false;
            for (String candidate : step.requiredAny) {
                if (lower.contains(candidate)) {
                    matchedAny = true;
                    break;
                }
            }
            if (!matchedAny) {
                return "Output missing any expected text from " + step.requiredAny;
            }
        }
        for (Pattern pattern : step.requiredPatterns) {
            if (!pattern.matcher(lower).find()) {
                return "Output failed pattern match /" + pattern.pattern() + "/";
            }
        }
        return null;
    }

    private static Map<String, String> snapshotTree(Path dir) {
        Map<String, String> snapshot = new TreeMap<>();
        if (!Files.isDirectory(dir)) {
            return snapshot;
        }
        try (Stream<Path> stream = Files.walk(dir)) {
            stream.filter(Files::isRegularFile).forEach(path -> {
                try {
                    String rel = dir.relativize(path).toString();
                    long size = Files.size(path);
                    long mtime = Files.getLastModifiedTime(path).toMillis();
                    snapshot.put(rel, size + ":" + mtime);
                } catch (IOException ignored) {
                    // Ignore transient unreadable files
                }
            });
        } catch (IOException ignored) {
            // Return partial snapshot
        }
        return snapshot;
    }

    private static void failWithSummary(
            GameTestHelper helper,
            Path summaryPath,
            List<String> summaryLines,
            String reason
    ) {
        summaryLines.add("result=FAIL");
        summaryLines.add("failure=" + reason);
        writeSummary(summaryPath, summaryLines);
        LOGGER.error("Match & Patch Fabric 26.2 smoke test FAILED: {}", reason);
        helper.fail(reason);
    }

    private static void writeSummary(Path path, List<String> lines) {
        try {
            Path abs = path.toAbsolutePath().normalize();
            if (abs.getParent() != null) {
                Files.createDirectories(abs.getParent());
            }
            Files.writeString(abs, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.warn("Could not write smoke test summary to {}: {}", path, e.getMessage());
        }
    }

    private static String singleLine(String text, int maxLen) {
        return truncate(text.replace('\r', ' ').replace('\n', ' '), maxLen);
    }

    private static String truncate(String text, int maxLen) {
        if (text.length() <= maxLen) {
            return text;
        }
        return text.substring(0, maxLen) + "...";
    }

    private record CommandStep(
            String command,
            String label,
            List<String> requiredAll,
            List<String> requiredAny,
            List<String> forbiddenSubstrings,
            List<Pattern> requiredPatterns
    ) {}

    private static final class RunnerState {
        final List<CommandStep> steps;
        final long timeoutSeconds;
        int stepIndex = 0;
        boolean dispatched = false;
        boolean done = false;
        long stepStartNanos = 0L;
        long firstMessageTick = -1L;

        RunnerState(List<CommandStep> steps, long timeoutSeconds) {
            this.steps = steps;
            this.timeoutSeconds = timeoutSeconds;
        }

        CommandStep currentStep() {
            return steps.get(stepIndex);
        }
    }

    private static final class CapturingCommandSource implements CommandSource {
        private final CopyOnWriteArrayList<String> messages = new CopyOnWriteArrayList<>();

        @Override
        public void sendSystemMessage(Component component) {
            if (component != null) {
                String text = component.getString();
                if (text != null && !text.isBlank()) {
                    messages.add(text);
                }
            }
        }

        @Override
        public boolean acceptsSuccess() {
            return true;
        }

        @Override
        public boolean acceptsFailure() {
            return true;
        }

        @Override
        public boolean shouldInformAdmins() {
            return false;
        }

        void clear() {
            messages.clear();
        }

        boolean hasMessages() {
            return !messages.isEmpty();
        }

        List<String> snapshot() {
            return new ArrayList<>(messages);
        }
    }
}
