package osertsuite.discover;

import javax.swing.JPanel;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Insets;
import java.awt.LayoutManager;

/**
 * Equal cells in as many columns as fit: at least {@code minCell} wide each and at most {@code maxColumns} columns,
 * the rows below the first wrapping when the width is short. Its height follows its width, so it takes the width it
 * is given and asks for the height that gives; a page that scrolls only downwards never has to scroll sideways.
 */
final class ResponsiveGrid extends JPanel {
    private final int minCell, maxColumns, gap;
    private int columns;

    ResponsiveGrid(int minCell, int maxColumns, int gap) {
        super(null);
        this.minCell = minCell;
        this.maxColumns = maxColumns;
        this.gap = gap;
        setLayout(new LayoutManager() {
            @Override public void addLayoutComponent(String name, Component c) { }
            @Override public void removeLayoutComponent(Component c) { }
            @Override public Dimension preferredLayoutSize(Container p) { return sizeFor(p, columnsFor(p.getWidth() - insetsWidth(p))); }
            @Override public Dimension minimumLayoutSize(Container p) { return new Dimension(minCell, sizeFor(p, 1).height); }
            @Override public void layoutContainer(Container p) {
                int inner = p.getWidth() - insetsWidth(p), cols = columnsFor(inner);
                Insets in = p.getInsets();
                int cell = Math.max(1, (inner - (cols - 1) * gap) / cols), rowH = rowHeight(p);
                for (int i = 0; i < p.getComponentCount(); i++) {
                    int r = i / cols, c = i % cols;
                    p.getComponent(i).setBounds(in.left + c * (cell + gap), in.top + r * (rowH + gap), cell, rowH);
                }
                // The number of rows decides the height asked for, so a change of columns asks for a new layout.
                if (cols != columns) { columns = cols; revalidate(); }
            }
        });
    }

    /** How many columns fit in this width. */
    int columnsFor(int width) {
        if (width <= 0) return maxColumns;
        return Math.max(1, Math.min(maxColumns, (width + gap) / (minCell + gap)));
    }

    private static int insetsWidth(Container p) { Insets in = p.getInsets(); return in.left + in.right; }

    private static int rowHeight(Container p) {
        int h = 0;
        for (Component c : p.getComponents()) h = Math.max(h, c.getPreferredSize().height);
        return h;
    }

    private Dimension sizeFor(Container p, int cols) {
        int n = p.getComponentCount(), rows = n == 0 ? 0 : (n + cols - 1) / cols;
        Insets in = p.getInsets();
        int w = Math.max(minCell, p.getWidth() - insetsWidth(p));
        return new Dimension(w + in.left + in.right, rows * rowHeight(p) + Math.max(0, rows - 1) * gap + in.top + in.bottom);
    }

    /** Never taller than it asks to be, so the page's column does not stretch it. */
    @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
}
