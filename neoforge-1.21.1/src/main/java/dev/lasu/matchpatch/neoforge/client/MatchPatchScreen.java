package dev.lasu.matchpatch.neoforge.client;

import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionRequest;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionResponse;
import dev.lasu.matchpatch.core.net.UiSyncPayload.OpenUiPayload;
import dev.lasu.matchpatch.core.ui.MatchPatchController;
import dev.lasu.matchpatch.core.ui.UiHost;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.ModList;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

public final class MatchPatchScreen extends Screen implements UiHost {
    private final Map<String, Button> buttons = new HashMap<>();
    private final Map<String, EditBox> textBoxes = new HashMap<>();
    private final List<Tooltip> tooltips = new ArrayList<>();
    private MatchPatchController controller;
    private GuiGraphics graphics;
    private final Map<String, ItemStack> stacks = new HashMap<>();
    private boolean updatingTextBox;

    private record Tooltip(List<Component> lines, int x, int y) {}

    public MatchPatchScreen(OpenUiPayload payload) {
        super(Component.literal("Match & Patch"));
        controller = new MatchPatchController(this, payload, MatchPatchController.REMEMBERED);
    }

    void reopen(OpenUiPayload payload) {
        controller = new MatchPatchController(this, payload, MatchPatchController.REMEMBERED);
        init();
    }

    boolean hasUnsavedEdits() { return controller.hasUnsavedEdits(); }

    void onResponse(ActionResponse response) { controller.onActionResponse(response); }

    boolean isWaiting() { return controller.isBusy(); }

    @Override public boolean isPauseScreen() { return false; }
    @Override protected void init() { controller.init(width, height); }

    @Override
    public void render(GuiGraphics graphics, int mx, int my, float partialTick) {
        tooltips.clear();
        try {
            super.render(graphics, mx, my, partialTick);
            for (Tooltip tooltip : tooltips) {
                graphics.renderComponentTooltip(font, tooltip.lines(), tooltip.x(), tooltip.y());
            }
        } finally {
            tooltips.clear();
        }
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mx, int my, float partialTick) {
        // Screen.render draws this layer before its native widgets.
        super.renderBackground(graphics, mx, my, partialTick);
        this.graphics = graphics;
        try {
            controller.render(mx, my);
        } finally {
            this.graphics = null;
        }
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        boolean handled = super.mouseClicked(mx, my, button);
        // A button that rebuilt the menu is gone by now, but vanilla focuses it anyway.
        if (!handled || !children().contains(getFocused())) setFocused(null);
        return handled || controller.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        return (button == 0 && controller.mouseDragged(mx, my, button, dx, dy))
                || super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        boolean handled = button == 0 && controller.mouseReleased(mx, my, button);
        return super.mouseReleased(mx, my, button) || handled;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double scrollX, double scrollY) {
        return controller.mouseScrolled(mx, my, scrollY) || super.mouseScrolled(mx, my, scrollX, scrollY);
    }

    @Override public boolean shouldCloseOnEsc() { return false; }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        return controller.arrowPressed(keyCode) || super.keyPressed(keyCode, scanCode, modifiers)
                || controller.keyPressed(keyCode, modifiers, GLFW.glfwGetKeyName(keyCode, scanCode));
    }

    @Override
    public void onClose() {
        controller.keyPressed(GLFW.GLFW_KEY_ESCAPE);
    }

    @Override public void fill(int x1, int y1, int x2, int y2, int argb) { graphics.fill(x1, y1, x2, y2, argb); }

    @Override
    public void drawString(String text, int x, int y, int argb, boolean shadow) {
        graphics.drawString(font, text, x, y, argb, shadow);
    }

    @Override public int textWidth(String text) { return font.width(text); }
    @Override public void renderItem(String itemId, int x, int y) { graphics.renderItem(itemStack(itemId), x, y); }

    @Override
    public void renderTooltip(List<String> lines, int mouseX, int mouseY) {
        tooltips.add(new Tooltip(lines.stream().<Component>map(Component::literal).toList(), mouseX, mouseY));
    }

    @Override public void enableScissor(int x1, int y1, int x2, int y2) { graphics.enableScissor(x1, y1, x2, y2); }
    @Override public void disableScissor() { graphics.disableScissor(); }

    @Override
    public void playClickSound() {
        minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
    }

    private ItemStack itemStack(String itemId) {
        return stacks.computeIfAbsent(itemId, key -> {
            ResourceLocation id = ResourceLocation.tryParse(key);
            return id == null ? ItemStack.EMPTY
                    : BuiltInRegistries.ITEM.getOptional(id).map(ItemStack::new).orElse(ItemStack.EMPTY);
        });
    }

    @Override
    public String itemDisplayName(String itemId) {
        ItemStack stack = itemStack(itemId);
        return stack.isEmpty() ? null : stack.getHoverName().getString();
    }

    @Override
    public List<String> tagItemIds(String tagId) {
        ResourceLocation id = ResourceLocation.tryParse(tagId);
        if (id == null) return List.of();
        return BuiltInRegistries.ITEM.getTag(TagKey.create(Registries.ITEM, id)).stream()
                .flatMap(tag -> tag.stream()).map(Holder::unwrapKey).flatMap(Optional::stream)
                .map(key -> key.location().toString()).toList();
    }

    @Override public List<String> allItemIds() { return BuiltInRegistries.ITEM.keySet().stream().map(ResourceLocation::toString).toList(); }

    @Override
    public List<String> allTagIds() {
        return BuiltInRegistries.ITEM.getTagNames().map(tag -> tag.location().toString()).toList();
    }

    @Override
    public String modDisplayName(String modId) {
        return ModList.get().getModContainerById(modId).map(mod -> mod.getModInfo().getDisplayName()).orElse(null);
    }

    @Override
    public void clearWidgets() {
        clearFocus();
        super.clearWidgets();
        buttons.clear();
        textBoxes.clear();
    }

    @Override
    public void addButton(String id, int x, int y, int w, int h, String label, boolean active, Runnable onClick) {
        Button button = Button.builder(Component.literal(label), ignored -> onClick.run()).bounds(x, y, w, h).build();
        button.active = active;
        buttons.put(id, addRenderableWidget(button));
    }

    @Override
    public void addTextBox(String id, int x, int y, int w, int h, String hint, String value, Consumer<String> onChange) {
        Component prompt = Component.literal(hint);
        EditBox box = new EditBox(font, x, y, w, h, prompt);
        box.setMaxLength(256);
        box.setHint(prompt);
        box.setValue(value);
        box.setResponder(text -> {
            if (!updatingTextBox) onChange.accept(text);
        });
        textBoxes.put(id, addRenderableWidget(box));
    }

    @Override public void setButtonLabel(String id, String label) { buttons.get(id).setMessage(Component.literal(label)); }
    @Override public void setButtonActive(String id, boolean active) { buttons.get(id).active = active; }

    @Override
    public void focusTextBox(String id) {
        setFocused(textBoxes.get(id));
    }
    @Override
    public boolean isTextBoxFocused() {
        return getFocused() instanceof EditBox;
    }
    @Override
    public boolean isShiftDown() {
        return hasShiftDown();
    }
    @Override
    public void copyToClipboard(String text) {
        minecraft.keyboardHandler.setClipboard(text);
    }
    @Override
    public void setTextBoxValue(String id, String value) {
        updatingTextBox = true;
        try {
            textBoxes.get(id).setValue(value);
        } finally {
            updatingTextBox = false;
        }
    }

    @Override public void sendAction(ActionRequest request) { ClientPacketHandler.send(this, request); }
    @Override public void closeScreen() { super.onClose(); }
    @Override public long nowMillis() { return System.currentTimeMillis(); }
    @Override public boolean isLocalServer() { return minecraft.isLocalServer(); }
}
