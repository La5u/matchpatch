package dev.lasu.matchpatch.core.ui;

import dev.lasu.matchpatch.core.net.UiSyncPayload;

import java.util.List;
import java.util.function.Consumer;

/** Bridge between the shared controller and a loader's native screen and item registry. */
public interface UiHost {
    void fill(int x1, int y1, int x2, int y2, int argb);
    void drawString(String text, int x, int y, int argb, boolean shadow);
    int textWidth(String text);
    void renderItem(String itemId, int x, int y);
    /** Hosts can queue this call and draw the tooltip after their native widgets. */
    void renderTooltip(List<String> lines, int mouseX, int mouseY);
    void enableScissor(int x1, int y1, int x2, int y2);
    void disableScissor();
    void playClickSound();

    String itemDisplayName(String itemId);
    /** Takes a bare tag ID, without the leading '#'. */
    List<String> tagItemIds(String tagId);
    List<String> allItemIds();
    List<String> allTagIds();

    void clearWidgets();
    void addButton(String id, int x, int y, int w, int h, String label, boolean active, Runnable onClick);
    void addTextBox(String id, int x, int y, int w, int h, String hint, String value, Consumer<String> onChange);
    void setButtonLabel(String id, String label);
    void setButtonActive(String id, boolean active);
    void setTextBoxValue(String id, String value);
    /** Takes the focus away from every widget when the ID is null. */
    void focusTextBox(String id);
    boolean isTextBoxFocused();
    boolean isShiftDown();
    void copyToClipboard(String text);

    void sendAction(UiSyncPayload.ActionRequest request);
    void closeScreen();
    long nowMillis();

    default boolean isLocalServer() {
        return true;
    }

    /** Return the loader's mod display name when available. */
    default String modDisplayName(String modId) {
        return null;
    }
}
