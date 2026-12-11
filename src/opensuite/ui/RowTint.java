package opensuite.ui;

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

/** Paints a highlighted item's row in its highlight colour, in every column, unless the row is selected. */
public final class RowTint {
    private RowTint() {}

    /**
     * Tint the table's rows: {@code highlightAt} gives the highlight name of a model row ("" or null for none).
     * Columns added later, such as custom columns, are tinted too.
     */
    public static void install(JTable table, IntFunction<String> highlightAt) {
        for (int c = 0; c < table.getColumnModel().getColumnCount(); c++) wrap(table, table.getColumnModel().getColumn(c), highlightAt);
        table.getColumnModel().addColumnModelListener(new TableColumnModelListener() {
            @Override public void columnAdded(TableColumnModelEvent e) { wrap(table, table.getColumnModel().getColumn(e.getToIndex()), highlightAt); }
            @Override public void columnRemoved(TableColumnModelEvent e) { }
            @Override public void columnMoved(TableColumnModelEvent e) { }
            @Override public void columnMarginChanged(ChangeEvent e) { }
            @Override public void columnSelectionChanged(ListSelectionEvent e) { }
        });
    }

    private static void wrap(JTable table, TableColumn column, IntFunction<String> highlightAt) {
        TableCellRenderer base = column.getCellRenderer();
        if (base instanceof Tinted) return;
        if (base == null) base = table.getDefaultRenderer(table.getModel().getColumnClass(column.getModelIndex()));
        column.setCellRenderer(new Tinted(base, highlightAt));
    }

    private static final class Tinted implements TableCellRenderer {
        private final TableCellRenderer inner;
        private final IntFunction<String> highlightAt;

        Tinted(TableCellRenderer inner, IntFunction<String> highlightAt) { this.inner = inner; this.highlightAt = highlightAt; }

        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean focus, int row, int col) {
            Component c = inner.getTableCellRendererComponent(t, v, sel, focus, row, col);
            if (sel) return c;
            Color h;
            try { h = Theme.highlight(highlightAt.apply(t.convertRowIndexToModel(row))); }
            catch (RuntimeException gone) { h = null; }   // a row removed while it was being painted
            if (h != null) {
                c.setBackground(h);
                c.setForeground(Theme.HIGHLIGHT_TEXT);
                if (c instanceof JComponent j) j.setOpaque(true);
            }
            return c;
        }
    }
}
