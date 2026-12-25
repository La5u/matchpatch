package dev.lasu.matchpatch.fabric;

import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionRequest;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionResponse;
import dev.lasu.matchpatch.core.net.UiSyncPayload.OpenUiPayload;
import dev.lasu.matchpatch.core.ui.MatchPatchController;
import dev.lasu.matchpatch.core.ui.UiHost;
import net.fabricmc.loader.api.FabricLoader;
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
import java.util.function.Consumer;
import org.lwjgl.glfw.GLFW;

public final class MatchPatchScreen extends Screen implements UiHost {
    private final MatchPatchController controller;
    private final Map<String, ItemStack> stacks = new HashMap<>();
    private final Map<String, Button> buttons = new HashMap<>();
    private final Map<String, EditBox> textBoxes = new HashMap<>();
    private GuiGraphics graphics;
    private Tooltip tooltip;
    private boolean updatingTextBox;
    private record Tooltip(List<Component> lines, int x, int y) {}

    MatchPatchScreen(OpenUiPayload payload) {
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
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.renderBackground(graphics, mouseX, mouseY, partialTick);
        this.graphics = graphics;
        tooltip = null;
        try {
            controller.render(mouseX, mouseY);
            super.render(graphics, mouseX, mouseY, partialTick);
            if (tooltip != null) {
                graphics.renderComponentTooltip(font, tooltip.lines(), tooltip.x(), tooltip.y());
            }
        } finally {
            this.graphics = null;
        }
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // The background is already drawn before the controller; super.render draws the widgets.
    }
    @Override
    public boolean isPauseScreen() {
        return false;
    }
    @Override
    public boolean shouldCloseOnEsc() {
        return false; // The controller handles Escape after native widgets.
    }
    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        return controller.arrowPressed(keyCode) || super.keyPressed(keyCode, scanCode, modifiers)
                || controller.keyPressed(keyCode, modifiers, GLFW.glfwGetKeyName(keyCode, scanCode));
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        boolean handled = super.mouseClicked(mouseX, mouseY, button);
        // A button that rebuilt the menu is gone by now, but vanilla focuses it anyway.
        if (!handled || !children().contains(getFocused())) setFocused(null);
        return handled || controller.mouseClicked(mouseX, mouseY, button);
    }
    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY)
                || controller.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }
    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        boolean released = super.mouseReleased(mouseX, mouseY, button);
        return controller.mouseReleased(mouseX, mouseY, button) || released;
    }
    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
                || controller.mouseScrolled(mouseX, mouseY, scrollY);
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
        ItemStack stack = stack(itemId);
        if (!stack.isEmpty()) {
            graphics.renderItem(stack, x, y);
        }
    }
    @Override
    public void renderTooltip(List<String> lines, int mouseX, int mouseY) {
        tooltip = new Tooltip(lines.stream().<Component>map(Component::literal).toList(), mouseX, mouseY);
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

    @Override
    public String itemDisplayName(String itemId) {
        ItemStack stack = stack(itemId);
        return stack.isEmpty() ? itemId : stack.getHoverName().getString();
    }

    private ItemStack stack(String itemId) {
        return stacks.computeIfAbsent(itemId, key -> {
            ResourceLocation id = ResourceLocation.tryParse(key);
            return id == null ? ItemStack.EMPTY
                    : BuiltInRegistries.ITEM.getOptional(id).map(item -> item.getDefaultInstance()).orElse(ItemStack.EMPTY);
        });
    }

    @Override
    public List<String> tagItemIds(String tagId) {
        ResourceLocation id = ResourceLocation.tryParse(tagId);
        return id == null ? List.of() : BuiltInRegistries.ITEM.getTag(TagKey.create(Registries.ITEM, id))
                .map(tag -> tag.stream().map(holder -> BuiltInRegistries.ITEM.getKey(holder.value()).toString()).toList())
                .orElseGet(List::of);
    }

    @Override
    public List<String> allItemIds() {
        return BuiltInRegistries.ITEM.keySet().stream().map(ResourceLocation::toString).sorted().toList();
    }

    @Override
    public List<String> allTagIds() {
        return BuiltInRegistries.ITEM.getTagNames().map(tag -> tag.location().toString()).sorted().toList();
    }
    @Override
    public String modDisplayName(String modId) {
        return FabricLoader.getInstance().getModContainer(modId).map(mod -> mod.getMetadata().getName()).orElse(null);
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
        Button button = Button.builder(Component.literal(label), widget -> onClick.run()).bounds(x, y, w, h).build();
        button.active = active;
        buttons.put(id, addRenderableWidget(button));
    }
    @Override
    public void addTextBox(String id, int x, int y, int w, int h, String hint, String value, Consumer<String> onChange) {
        EditBox box = new EditBox(font, x, y, w, h, Component.literal(hint));
        box.setMaxLength(256);
        box.setHint(Component.literal(hint));
        box.setValue(value);
        box.setResponder(text -> {
            if (!updatingTextBox) onChange.accept(text);
        });
        textBoxes.put(id, addRenderableWidget(box));
    }
    @Override
    public void setButtonLabel(String id, String label) {
        Button button = buttons.get(id);
        if (button != null) button.setMessage(Component.literal(label));
    }
    @Override
    public void setButtonActive(String id, boolean active) {
        Button button = buttons.get(id);
        if (button != null) button.active = active;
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
        EditBox box = textBoxes.get(id);
        if (box != null && !box.getValue().equals(value)) {
            updatingTextBox = true;
            try {
                box.setValue(value);
            } finally {
                updatingTextBox = false;
            }
        }
    }

    @Override
    public void sendAction(ActionRequest request) {
        MatchPatchFabricClient.send(this, request);
    }
    @Override
    public void closeScreen() {
        super.onClose();
    }
    @Override
    public long nowMillis() {
        return System.currentTimeMillis();
    }
    @Override
    public boolean isLocalServer() {
        return minecraft.hasSingleplayerServer();
    }
}
