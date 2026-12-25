package dev.lasu.matchpatch.core.selftest;

import dev.lasu.matchpatch.core.model.ItemInfo;
import dev.lasu.matchpatch.core.model.RegistrySnapshot;
import dev.lasu.matchpatch.core.net.UiSyncPayload.ActionRequest;
import dev.lasu.matchpatch.core.ui.UiHost;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** A UiHost without a screen. It records widgets and icons so the self-test can click through the real controller. */
final class HeadlessUiHost implements UiHost {
    static final class Button {
        int x, y, width, height;
        String label;
        boolean active;
        Runnable click;
    }

    record Icon(String itemId, int x, int y) {}

    final Map<String, Button> buttons = new LinkedHashMap<>();
    final Map<String, Consumer<String>> textBoxes = new HashMap<>();
    final List<Icon> icons = new ArrayList<>();
    final List<String> problems = new ArrayList<>();
    ActionRequest request;
    int scissorDepth;
    int width;
    int height;
    private final Map<String, String> names = new HashMap<>();
    private final List<String> itemIds = new ArrayList<>();
    private final Map<String, List<String>> tags;

    HeadlessUiHost(RegistrySnapshot snapshot) {
        for (ItemInfo item : snapshot.items()) {
            names.put(item.id(), item.displayName());
            itemIds.add(item.id());
        }
        tags = snapshot.tags();
    }

    void beginFrame() {
        icons.clear();
    }

    boolean press(String id) {
        Button button = buttons.get(id);
        if (button == null || !button.active) {
            return false;
        }
        button.click.run();
        return true;
    }

    void checkLayout(String where) {
        buttons.forEach((id, button) -> {
            if (textWidth(button.label) + 8 > button.width || button.label.endsWith("...")) {
                problems.add(where + ": label of " + id + " does not fit: " + button.label);
            }
            if (button.x < 0 || button.y < 0 || button.x + button.width > width || button.y + button.height > height) {
                problems.add(where + ": button " + id + " is off screen");
            }
        });
        if (scissorDepth != 0) {
            problems.add(where + ": scissor depth " + scissorDepth + " after render");
            scissorDepth = 0;
        }
    }

    @Override public void fill(int x1, int y1, int x2, int y2, int argb) {}
    @Override public void drawString(String text, int x, int y, int argb, boolean shadow) {}
    @Override public int textWidth(String text) { return text == null ? 0 : text.codePointCount(0, text.length()) * 6; }
    @Override public void renderItem(String itemId, int x, int y) { icons.add(new Icon(itemId, x, y)); }
    @Override public void renderTooltip(List<String> lines, int mouseX, int mouseY) {}
    @Override public void enableScissor(int x1, int y1, int x2, int y2) { scissorDepth++; }
    @Override public void disableScissor() { scissorDepth--; }
    @Override public void playClickSound() {}
    @Override public String itemDisplayName(String itemId) { return names.get(itemId); }
    @Override public List<String> tagItemIds(String tagId) {
        String plain = tagId.startsWith("#") ? tagId.substring(1) : tagId;
        return tags.getOrDefault(plain, List.of());
    }
    @Override public List<String> allItemIds() { return itemIds; }
    @Override public List<String> allTagIds() { return List.copyOf(tags.keySet()); }
    @Override public void clearWidgets() { buttons.clear(); textBoxes.clear(); }

    @Override
    public void addButton(String id, int x, int y, int w, int h, String label, boolean active, Runnable onClick) {
        var button = new Button();
        button.x = x;
        button.y = y;
        button.width = w;
        button.height = h;
        button.label = label;
        button.active = active;
        button.click = onClick;
        if (buttons.put(id, button) != null) {
            problems.add("duplicate button id " + id);
        }
    }

    @Override public void addTextBox(String id, int x, int y, int w, int h, String hint, String value,
                                     Consumer<String> onChange) { textBoxes.put(id, onChange); }
    @Override public void setButtonLabel(String id, String label) { buttons.get(id).label = label; }
    @Override public void setButtonActive(String id, boolean active) { buttons.get(id).active = active; }
    @Override public void focusTextBox(String id) {}
    @Override public boolean isTextBoxFocused() { return false; }
    @Override public boolean isShiftDown() { return false; }
    @Override public void copyToClipboard(String text) {}
    @Override public void setTextBoxValue(String id, String value) { textBoxes.get(id).accept(value); }
    @Override public void sendAction(ActionRequest request) { this.request = request; }
    @Override public void closeScreen() {}
    @Override public long nowMillis() { return System.currentTimeMillis(); }
}
