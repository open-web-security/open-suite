package osertsuite.ui;

import javax.swing.JComponent;
import javax.swing.JTable;
import javax.swing.event.ChangeEvent;
import javax.swing.event.ListSelectionEvent;
import javax.swing.event.TableColumnModelEvent;
import javax.swing.event.TableColumnModelListener;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableColumn;
import java.awt.Color;
import java.awt.Component;
import java.util.function.IntFunction;

/**
 * Paints a highlighted item's row in its highlight colour, in every column, unless the row is selected.
 *
 * <p>Swing's usual cell renderer keeps a background or foreground set on it and uses it for every row after, so a
 * cell this tinted is put back to the renderer's own colours before it paints a row that is not highlighted.
 */
public final class RowTint {
    private RowTint() {}

    /**
     * Tint the table's rows: {@code colourAt} gives the highlight colour of a model row, or null for none.
     * Columns added later, such as custom columns, are tinted too.
     */
    public static void install(JTable table, IntFunction<Color> colourAt) {
        IntFunction<Color> highlightAt = colourAt;
        for (int c = 0; c < table.getColumnModel().getColumnCount(); c++) wrap(table, table.getColumnModel().getColumn(c), highlightAt);
        table.getColumnModel().addColumnModelListener(new TableColumnModelListener() {
            @Override public void columnAdded(TableColumnModelEvent e) { wrap(table, table.getColumnModel().getColumn(e.getToIndex()), highlightAt); }
            @Override public void columnRemoved(TableColumnModelEvent e) { }
            @Override public void columnMoved(TableColumnModelEvent e) { }
            @Override public void columnMarginChanged(ChangeEvent e) { }
            @Override public void columnSelectionChanged(ListSelectionEvent e) { }
        });
    }

    private static void wrap(JTable table, TableColumn column, IntFunction<Color> highlightAt) {
        TableCellRenderer base = column.getCellRenderer();
        if (base instanceof Tinted) return;
        if (base == null) base = table.getDefaultRenderer(table.getModel().getColumnClass(column.getModelIndex()));
        column.setCellRenderer(new Tinted(base, highlightAt));
    }

    /** The cells tinted and not yet put back. One for all tables: columns, and often tables, share one renderer's cell. Painting is on the event thread only. */
    private static final java.util.Set<Component> tinted = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    private static final class Tinted implements TableCellRenderer {
        private final TableCellRenderer inner;
        private final IntFunction<Color> highlightAt;

        Tinted(TableCellRenderer inner, IntFunction<Color> highlightAt) { this.inner = inner; this.highlightAt = highlightAt; }

        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean focus, int row, int col) {
            Component c = inner.getTableCellRendererComponent(t, v, sel, focus, row, col);
            if (tinted.remove(c)) {
                // Painted for a highlighted row last time: forget that colour and let the renderer paint this row afresh.
                c.setBackground(null);
                c.setForeground(null);
                c = inner.getTableCellRendererComponent(t, v, sel, focus, row, col);
            }
            if (sel) return c;
            Color h;
            try { h = highlightAt.apply(t.convertRowIndexToModel(row)); }
            catch (RuntimeException gone) { h = null; }   // a row removed while it was being painted
            if (h != null) {
                c.setBackground(h);
                c.setForeground(Theme.HIGHLIGHT_TEXT);
                if (c instanceof JComponent j) j.setOpaque(true);
                tinted.add(c);
            }
            return c;
        }
    }
}
