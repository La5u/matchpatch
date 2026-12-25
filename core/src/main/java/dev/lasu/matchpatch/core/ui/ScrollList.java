package dev.lasu.matchpatch.core.ui;

import java.util.List;
import java.util.function.Predicate;

/** Fixed-height rows with a scroll bar. Only whole rows are drawn, so none is cut off at the top or bottom. */
final class ScrollList<T> {
    static final int BAR_WIDTH = 6;

    @FunctionalInterface
    interface RowRenderer<T> {
        void render(T row, int x, int y, int width, boolean hovered);
    }

    private final int rowHeight;
    private List<T> rows = List.of();
    private int x;
    private int y;
    private int width;
    private int frameHeight;
    /** The part of the frame that whole rows fill. */
    private int height;
    private double scroll;
    private boolean dragging;

    ScrollList(int rowHeight) {
        this.rowHeight = rowHeight;
    }

    void bounds(int x, int y, int width, int height) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.frameHeight = Math.max(0, height);
        this.height = frameHeight / rowHeight * rowHeight;
        scrollTo(scroll);
    }

    /** Keeps the scroll position as far as the new rows allow. */
    void rows(List<T> rows) {
        this.rows = rows;
        scrollTo(scroll);
    }

    List<T> rows() {
        return rows;
    }

    int x() {
        return x;
    }

    int y() {
        return y;
    }

    int rowWidth() {
        return width - BAR_WIDTH;
    }

    void scrollTo(double value) {
        scroll = Math.max(0, Math.min(value, maxScroll()));
    }

    /** The scroll position stays exact so that small touchpad steps add up. */
    private int offset() {
        return (int) Math.round(scroll / rowHeight) * rowHeight;
    }

    private int maxScroll() {
        return Math.max(0, rows.size() * rowHeight - height);
    }

    private boolean contains(double mouseX, double mouseY) {
        return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }

    T rowAt(double mouseX, double mouseY) {
        if (!contains(mouseX, mouseY) || mouseX >= x + rowWidth()) {
            return null;
        }
        int index = (int) ((mouseY - y + offset()) / rowHeight);
        return index < rows.size() ? rows.get(index) : null;
    }

    int rowsPerPage() {
        return Math.max(1, height / rowHeight);
    }

    /** The selectable row this far from the given one, or the nearest at either end. Null when there is none. */
    T step(T from, int by, Predicate<T> selectable) {
        int way = by < 0 ? -1 : 1;
        int current = from == null ? -1 : rows.indexOf(from);
        int start = current < 0 ? (way > 0 ? 0 : rows.size() - 1)
                : Math.max(0, Math.min(current + by, rows.size() - 1));
        for (int index = start; index >= 0 && index < rows.size(); index += way) {
            if (selectable.test(rows.get(index))) return rows.get(index);
        }
        for (int index = start - way; index >= 0 && index < rows.size(); index -= way) {
            if (selectable.test(rows.get(index))) return rows.get(index);
        }
        return null;
    }

    /** Scrolls just enough to show the row. */
    void reveal(T row) {
        int index = row == null ? -1 : rows.indexOf(row);
        if (index < 0) return;
        int offset = offset();
        if (index * rowHeight < offset) scrollTo(index * rowHeight);
        else if ((index + 1) * rowHeight > offset + height) scrollTo((index + 1) * rowHeight - height);
    }

    void render(UiHost graphics, int mouseX, int mouseY, RowRenderer<T> renderer) {
        graphics.fill(x, y, x + width, y + frameHeight, 0xA0000000);
        graphics.enableScissor(x, y, x + width, y + height);
        try {
            int offset = offset();
            T hovered = rowAt(mouseX, mouseY);
            int last = Math.min(rows.size(), (offset + height) / rowHeight);
            for (int index = offset / rowHeight; index < last; index++) {
                int rowY = y + index * rowHeight - offset;
                if (index % 2 == 1) {
                    graphics.fill(x, rowY, x + rowWidth(), rowY + rowHeight, 0x10FFFFFF);
                }
                boolean hover = hovered != null && mouseY >= rowY && mouseY < rowY + rowHeight;
                if (hover) {
                    graphics.fill(x, rowY, x + rowWidth(), rowY + rowHeight, 0x28FFFFFF);
                }
                renderer.render(rows.get(index), x, rowY, rowWidth(), hover);
            }
        } finally {
            graphics.disableScissor();
        }
        if (height > 0 && maxScroll() > 0) {
            int barX = x + rowWidth();
            int barY = y + (int) ((height - barHeight()) * scroll / maxScroll());
            graphics.fill(barX, y, barX + BAR_WIDTH, y + height, 0xFF000000);
            graphics.fill(barX, barY, barX + BAR_WIDTH, barY + barHeight(), 0xFF808080);
            graphics.fill(barX, barY, barX + BAR_WIDTH - 1, barY + barHeight() - 1, 0xFFC0C0C0);
        }
    }

    private int barHeight() {
        return Math.max(Math.min(16, height), height * height / Math.max(1, rows.size() * rowHeight));
    }

    boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (!contains(mouseX, mouseY)) {
            return false;
        }
        scrollTo(scroll - delta * rowHeight * 2);
        return true;
    }

    /** Starts dragging when the scroll bar was clicked. */
    boolean startDrag(double mouseX, double mouseY) {
        dragging = maxScroll() > 0 && contains(mouseX, mouseY) && mouseX >= x + rowWidth();
        if (dragging) drag(mouseY);
        return dragging;
    }

    boolean drag(double mouseY) {
        if (dragging && height > barHeight()) {
            scrollTo((mouseY - y - barHeight() / 2.0) / (height - barHeight()) * maxScroll());
        }
        return dragging;
    }

    void stopDrag() {
        dragging = false;
    }
}
