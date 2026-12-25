package dev.lasu.matchpatch.fabric;

import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionRequest;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionResponse;
import dev.lasu.matchpatch.core.net.UiSyncPayload.OpenUiPayload;
import dev.lasu.matchpatch.core.ui.MatchPatchController;
import dev.lasu.matchpatch.core.ui.UiHost;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.lwjgl.glfw.GLFW;

public final class MatchPatchScreen extends Screen implements UiHost {
    private final MatchPatchController controller;
    private final Map<String, Button> buttons = new HashMap<>();
    private final Map<String, EditBox> textBoxes = new HashMap<>();
    private final Map<String, ItemStack> stacks = new HashMap<>();
    private GuiGraphics graphics;
    private Tooltip tooltip;

    private record Tooltip(List<Component> lines, int x, int y) {}

    public MatchPatchScreen(OpenUiPayload payload) {
        super(Component.literal("Match & Patch"));
        controller = new MatchPatchController(this, payload, MatchPatchController.REMEMBERED);
    }

    boolean hasUnsavedEdits() { return controller.hasUnsavedEdits(); }

    void onResponse(ActionResponse response) {
        controller.onActionResponse(response);
    }

    @Override
    protected void init() {
        controller.init(width, height);
    }
    @Override
    public void tick() {
        textBoxes.values().forEach(EditBox::tick);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.graphics = graphics;
        tooltip = null;
        try {
            renderBackground(graphics);
            controller.render(mouseX, mouseY);
            super.render(graphics, mouseX, mouseY, partialTick);
            if (tooltip != null) {
                graphics.renderTooltip(font, tooltip.lines(), Optional.empty(), tooltip.x(), tooltip.y());
            }
        } finally {
            this.graphics = null;
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }
    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        return controller.arrowPressed(keyCode) || super.keyPressed(keyCode, scanCode, modifiers)
                || controller.keyPressed(keyCode, modifiers, GLFW.glfwGetKeyName(keyCode, scanCode));
    }
    @Override
    public boolean mouseClicked(double x, double y, int button) {
        boolean handled = super.mouseClicked(x, y, button);
        // A button that rebuilt the menu is gone by now, but vanilla focuses it anyway.
        if (!handled || !children().contains(getFocused())) setFocused(null);
        return handled || controller.mouseClicked(x, y, button);
    }
    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return controller.mouseDragged(x, y, button, dx, dy) || super.mouseDragged(x, y, button, dx, dy);
    }
    @Override
    public boolean mouseReleased(double x, double y, int button) {
        return controller.mouseReleased(x, y, button) || super.mouseReleased(x, y, button);
    }
    @Override
    public boolean mouseScrolled(double x, double y, double delta) {
        return super.mouseScrolled(x, y, delta) || controller.mouseScrolled(x, y, delta);
    }

    @Override
    public void fill(int x1, int y1, int x2, int y2, int argb) {
        graphics.fill(x1, y1, x2, y2, argb);
    }
    @Override
    public void drawString(String text, int x, int y, int argb, boolean shadow) {
        graphics.drawString(font, text, x, y, argb, shadow);
    }
    @Override
    public int textWidth(String text) {
        return font.width(text);
    }
    @Override
    public void renderItem(String itemId, int x, int y) {
        graphics.renderItem(stack(itemId), x, y);
    }
    @Override
    public void renderTooltip(List<String> lines, int x, int y) {
        tooltip = new Tooltip(lines.stream().<Component>map(Component::literal).toList(), x, y);
    }
    @Override
    public void enableScissor(int x1, int y1, int x2, int y2) {
        graphics.enableScissor(x1, y1, x2, y2);
    }
    @Override
    public void disableScissor() {
        graphics.disableScissor();
    }
    @Override
    public void playClickSound() {
        minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
    }

    private ItemStack stack(String itemId) {
        return stacks.computeIfAbsent(itemId, id -> {
            var key = ResourceLocation.tryParse(id);
            return key == null ? ItemStack.EMPTY : BuiltInRegistries.ITEM.getOptional(key)
                    .map(item -> item.getDefaultInstance()).orElse(ItemStack.EMPTY);
        });
    }
    @Override
    public String itemDisplayName(String itemId) {
        var stack = stack(itemId);
        return stack.isEmpty() ? itemId : stack.getHoverName().getString();
    }
    @Override
    public List<String> tagItemIds(String tagId) {
        var key = ResourceLocation.tryParse(tagId);
        return key == null ? List.of() : BuiltInRegistries.ITEM.getTag(TagKey.create(Registries.ITEM, key))
                .map(holders -> holders.stream().map(holder -> BuiltInRegistries.ITEM.getKey(holder.value()).toString()).toList())
                .orElseGet(List::of);
    }
    @Override
    public List<String> allItemIds() {
        return BuiltInRegistries.ITEM.keySet().stream().map(ResourceLocation::toString).toList();
    }
    @Override
    public List<String> allTagIds() {
        return BuiltInRegistries.ITEM.getTagNames().map(tag -> tag.location().toString()).toList();
    }

    @Override
    public void clearWidgets() {
        setFocused(null);
        super.clearWidgets();
        buttons.clear();
        textBoxes.clear();
    }
    @Override
    public void addButton(String id, int x, int y, int w, int h, String label, boolean active, Runnable onClick) {
        var button = Button.builder(Component.literal(label), ignored -> onClick.run()).bounds(x, y, w, h).build();
        button.active = active;
        buttons.put(id, addRenderableWidget(button));
    }
    @Override
    public void addTextBox(String id, int x, int y, int w, int h, String hint, String value, Consumer<String> onChange) {
        var box = new EditBox(font, x, y, w, h, Component.literal(hint));
        box.setMaxLength(100);
        box.setHint(Component.literal(hint));
        box.setValue(value);
        box.setResponder(onChange);
        textBoxes.put(id, addRenderableWidget(box));
    }
    @Override
    public void setButtonLabel(String id, String label) {
        buttons.get(id).setMessage(Component.literal(label));
    }
    @Override
    public void setButtonActive(String id, boolean active) {
        buttons.get(id).active = active;
    }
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
        textBoxes.get(id).setValue(value);
    }

    @Override
    public void sendAction(ActionRequest request) {
        MatchPatchFabricClient.sendAction(minecraft, this, request);
    }
    @Override
    public void closeScreen() {
        super.onClose();
    }
    @Override
    public long nowMillis() {
        return Util.getMillis();
    }
    @Override
    public boolean isLocalServer() {
        return minecraft.isLocalServer();
    }
    @Override
    public String modDisplayName(String modId) {
        return FabricLoader.getInstance().getModContainer(modId)
                .map(container -> container.getMetadata().getName()).orElse(null);
    }
}
