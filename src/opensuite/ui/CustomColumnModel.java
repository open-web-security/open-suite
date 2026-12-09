package opensuite.ui;

import opensuite.script.ColumnRun;
import opensuite.script.TableColumnFn;
import opensuite.script.api.HttpRequestResponse;
import opensuite.script.api.Utilities;

import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableModel;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * An ordinary table model with script-backed columns appended. The extra
 * columns answer {@link #getValueAt} and {@link #getColumnClass} themselves, so
 * a sorter orders them by the value the script computed, not by a cell's text.
 * Each value is computed once per row and cached by the row's identity; a
 * table event for one row drops just that row's values, so a response arriving
 * refreshes a status or length column.
 */
final class CustomColumnModel extends AbstractTableModel {
    private static final long serialVersionUID = 1L;

    private final TableModel base;
    private final ColumnRows rows;
    private final List<Extra> extras = new ArrayList<>();
    private final Utilities utilities = new Utilities(t -> { });

    private static final class Extra {
        final String name;
        final TableColumnFn fn;
        final Map<Object, Object> cache = new IdentityHashMap<>();
        Extra(String name, TableColumnFn fn) { this.name = name; this.fn = fn; }
    }

    CustomColumnModel(TableModel base, ColumnRows rows) {
        this.base = base;
        this.rows = rows;
        base.addTableModelListener(e -> {
            if (e.getFirstRow() >= 0 && e.getFirstRow() == e.getLastRow()) {
                Object key = rows.key(e.getFirstRow());
                for (Extra x : extras) x.cache.remove(key);
            } else {
                for (Extra x : extras) x.cache.clear();
            }
            fireTableChanged(e);
        });
    }

    TableModel base() { return base; }

    /** Add a column and return its model index. */
    int add(String name, TableColumnFn fn) {
        extras.add(new Extra(name, fn));
        fireTableStructureChanged();
        return base.getColumnCount() + extras.size() - 1;
    }

    @Override public int getRowCount() { return base.getRowCount(); }
    @Override public int getColumnCount() { return base.getColumnCount() + extras.size(); }

    @Override public String getColumnName(int col) {
        int n = base.getColumnCount();
        return col < n ? base.getColumnName(col) : extras.get(col - n).name;
    }

    @Override public Class<?> getColumnClass(int col) {
        int n = base.getColumnCount();
        if (col < n) return base.getColumnClass(col);
        Extra x = extras.get(col - n);
        for (int r = 0; r < getRowCount(); r++) {
            Object v = value(x, r);
            if (v != null) return v.getClass();
        }
        return Object.class;
    }

    @Override public Object getValueAt(int row, int col) {
        int n = base.getColumnCount();
        return col < n ? base.getValueAt(row, col) : value(extras.get(col - n), row);
    }

    private Object value(Extra x, int row) {
        Object key = rows.key(row);
        if (key == null) return "";
        if (x.cache.containsKey(key)) return x.cache.get(key);
        HttpRequestResponse rr = rows.message(row);
        Object out;
        if (rr == null) {
            out = "";
        } else {
            ColumnRun.Result ran = ColumnRun.value(x.fn, rr, utilities);
            if (ran.outcome() == ColumnRun.Outcome.TIMEOUT) {
                out = "script timed out (" + ColumnRun.limitSeconds() + " s)";
            } else if (ran.thrown() != null) {
                String why = ran.thrown().getMessage();
                out = "script error" + (why == null ? "" : ": " + why);
            } else {
                out = ran.value() == null ? "" : ran.value();
            }
        }
        x.cache.put(key, out);
        return out;
    }
}
