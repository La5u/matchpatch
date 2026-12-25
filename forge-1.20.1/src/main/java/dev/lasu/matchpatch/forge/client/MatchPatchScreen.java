package dev.lasu.matchpatch.forge.client;

import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionRequest;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionResponse;
import dev.lasu.matchpatch.core.net.UiSyncPayload.OpenUiPayload;
import dev.lasu.matchpatch.core.ui.MatchPatchController;
import dev.lasu.matchpatch.core.ui.UiHost;
import dev.lasu.matchpatch.forge.ForgeNetwork;
import net.minecraft.ChatFormatting;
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
import net.minecraftforge.fml.ModList;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public final class MatchPatchScreen extends Screen implements UiHost {
    private record QueuedTooltip(List<Component> lines, int x, int y) {}

    private final ItemLookup items = new ItemLookup();
    private final Map<String, Button> buttons = new HashMap<>();
    private final Map<String, EditBox> textBoxes = new HashMap<>();
    private final List<QueuedTooltip> tooltips = new ArrayList<>();
    private final MatchPatchController controller;
    private GuiGraphics graphics;
    private boolean updatingTextBox;

    public MatchPatchScreen(OpenUiPayload payload) {
        super(Component.literal("Match & Patch"));
        controller = new MatchPatchController(this, payload, MatchPatchController.REMEMBERED);
    }

    boolean hasUnsavedEdits() { return controller.hasUnsavedEdits(); }

    void onResponse(ActionResponse response) { controller.onActionResponse(response); }

    public boolean isBusy() { return controller.isBusy(); }

    @Override
    protected void init() { controller.init(width, height); }
    @Override
    public void tick() { textBoxes.values().forEach(EditBox::tick); }
    @Override
    public boolean isPauseScreen() { return false; }
    @Override
    public boolean shouldCloseOnEsc() { return false; }
    @Override
    public void onClose() { controller.keyPressed(GLFW.GLFW_KEY_ESCAPE); }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        return controller.arrowPressed(keyCode) || super.keyPressed(keyCode, scanCode, modifiers)
                || controller.keyPressed(keyCode, modifiers, GLFW.glfwGetKeyName(keyCode, scanCode));
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        boolean handled = super.mouseClicked(mouseX, mouseY, button);
        if (!handled || !children().contains(getFocused())) setFocused(null);
        return handled || controller.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        return controller.mouseDragged(mouseX, mouseY, button, dragX, dragY)
                || super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        return controller.mouseReleased(mouseX, mouseY, button) || super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        return controller.mouseScrolled(mouseX, mouseY, delta) || super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        this.graphics = graphics;
        try {
            controller.render(mouseX, mouseY);
            super.render(graphics, mouseX, mouseY, partialTick);
            for (QueuedTooltip tooltip : tooltips) {
                graphics.renderComponentTooltip(font, tooltip.lines(), tooltip.x(), tooltip.y());
            }
        } finally {
            this.graphics = null;
            tooltips.clear();
        }
    }

    @Override
    public void fill(int x1, int y1, int x2, int y2, int argb) { graphics.fill(x1, y1, x2, y2, argb); }
    @Override
    public void drawString(String text, int x, int y, int argb, boolean shadow) { graphics.drawString(font, text, x, y, argb, shadow); }
    @Override
    public int textWidth(String text) { return font.width(text); }
    @Override
    public void renderItem(String itemId, int x, int y) { graphics.renderItem(items.stack(itemId), x, y); }

    @Override
    public void renderTooltip(List<String> lines, int mouseX, int mouseY) {
        tooltips.add(new QueuedTooltip(lines.stream().<Component>map(Component::literal).toList(),
                mouseX, mouseY));
    }

    @Override
    public void enableScissor(int x1, int y1, int x2, int y2) { graphics.enableScissor(x1, y1, x2, y2); }
    @Override
    public void disableScissor() { graphics.disableScissor(); }
    @Override
    public void playClickSound() { minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1)); }

    @Override
    public String itemDisplayName(String itemId) {
        ItemStack stack = items.stack(itemId);
        return stack.isEmpty() ? null : stack.getHoverName().getString();
    }

    @Override
    public List<String> tagItemIds(String tagId) {
        if (!ResourceLocation.isValidResourceLocation(tagId)) return List.of();
        return BuiltInRegistries.ITEM.getTag(TagKey.create(Registries.ITEM, new ResourceLocation(tagId)))
                .map(holders -> holders.stream()
                        .map(holder -> BuiltInRegistries.ITEM.getKey(holder.value()).toString()).toList())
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
        return ModList.get().getModContainerById(modId).map(mod -> mod.getModInfo().getDisplayName()).orElse(null);
    }

    @Override
    public boolean isLocalServer() { return minecraft.hasSingleplayerServer(); }

    @Override
    public void clearWidgets() {
        setFocused(null);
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
        box.setMaxLength(id.equals("project") ? 64 : 100);
        box.setHint(Component.literal(hint).withStyle(ChatFormatting.DARK_GRAY));
        box.setValue(value);
        box.setResponder(text -> {
            if (!updatingTextBox) onChange.accept(text);
        });
        textBoxes.put(id, addRenderableWidget(box));
    }

    @Override
    public void setButtonLabel(String id, String label) { buttons.get(id).setMessage(Component.literal(label)); }
    @Override
    public void setButtonActive(String id, boolean active) { buttons.get(id).active = active; }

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

    @Override
    public void sendAction(ActionRequest request) {
        ClientPacketHandler.expect(this);
        try {
            ForgeNetwork.sendAction(request);
        } catch (IllegalArgumentException e) {
            ClientPacketHandler.expect(null);
            throw e;
        }
    }

    @Override
    public void closeScreen() { super.onClose(); }
    @Override
    public long nowMillis() { return Util.getMillis(); }
}
