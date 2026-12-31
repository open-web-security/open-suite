package osertsuite.ui;

import osertsuite.core.HttpMessage;
import osertsuite.script.Compiled;
import osertsuite.script.ScriptCompiler;
import osertsuite.script.TableColumnFn;
import osertsuite.script.api.HttpRequest;
import osertsuite.script.api.HttpRequestResponse;
import osertsuite.script.api.Utilities;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.table.AbstractTableModel;
import javax.tools.ToolProvider;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * A custom column compiles a body, shows the value it computes, sorts by that
 * value, caches it per row until the row changes, and keeps the table working
 * when a script throws or runs too long.
 */
public final class CustomColumnTest {

    private static ScriptCompiler compiler() { return new ScriptCompiler(ToolProvider.getSystemJavaCompiler()); }

    private static HttpRequestResponse exchange(int status) {
        HttpMessage req = new HttpMessage(("GET /x HTTP/1.1\r\nHost: x.test\r\n\r\n")
                .getBytes(StandardCharsets.ISO_8859_1));
        HttpMessage resp = new HttpMessage(("HTTP/1.1 " + status + " OK\r\nContent-Length: 3\r\n\r\nabc")
                .getBytes(StandardCharsets.ISO_8859_1));
        return new HttpRequestResponse(HttpRequest.of(null, req),
                osertsuite.script.api.HttpResponse.of(resp));
    }

    private static final class Row {
        final Object key;
        HttpRequestResponse rr;
        Row(Object key, HttpRequestResponse rr) { this.key = key; this.rr = rr; }
    }

    private static final class FakeModel extends AbstractTableModel {
        private static final long serialVersionUID = 1L;
        final List<Row> rows = new ArrayList<>();
        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return 1; }
        @Override public String getColumnName(int c) { return "URL"; }
        @Override public Object getValueAt(int r, int c) { return "/x"; }
        void changed(int row) { fireTableRowsUpdated(row, row); }
    }

    private static ColumnRows source(FakeModel model) {
        return new ColumnRows() {
            @Override public Object key(int row) { return model.rows.get(row).key; }
            @Override public HttpRequestResponse message(int row) { return model.rows.get(row).rr; }
        };
    }

    public void run() {
        Harness.suite("custom column");

        Harness.test("compiles and runs a column body", () -> {
            Compiled<TableColumnFn> c = compiler().compileColumn("return requestResponse.response().statusCode();");
            Expect.isTrue(c.ok(), "compiled: " + c.errors());
            try {
                Object v = c.fn().column(exchange(201), new Utilities(s -> { }));
                Expect.equal(v, 201, "status");
            } catch (Exception e) { throw new AssertionError(e); }
        });

        Harness.test("a compile error is given at the script's line", () -> {
            Compiled<TableColumnFn> c = compiler().compileColumn("return requestResponse.nope();");
            Expect.isFalse(c.ok(), "compiled");
            Expect.isTrue(c.errors().get(0).startsWith("line 1:"), "error: " + c.errors());
        });

        Harness.test("a cell shows the computed value and sorts by its type", () -> {
            FakeModel base = new FakeModel();
            base.rows.add(new Row(new Object(), exchange(200)));
            CustomColumnModel model = new CustomColumnModel(base, source(base));
            Compiled<TableColumnFn> c = compiler().compileColumn("return requestResponse.response().statusCode();");
            Expect.isTrue(c.ok(), "compiled: " + c.errors());
            int col = model.add("Status", c.fn());
            Expect.equal(model.getColumnCount(), 2, "columns");
            Expect.equal(model.getColumnName(col), "Status", "header");
            Expect.equal(model.getValueAt(0, col), 200, "value");
            Expect.equal(model.getColumnClass(col), Integer.class, "numeric column class");
        });

        Harness.test("a value is cached until its row changes", () -> {
            FakeModel base = new FakeModel();
            base.rows.add(new Row(new Object(), exchange(200)));
            CustomColumnModel model = new CustomColumnModel(base, source(base));
            Compiled<TableColumnFn> c = compiler().compileColumn("return requestResponse.response().statusCode();");
            int col = model.add("Status", c.fn());
            Expect.equal(model.getValueAt(0, col), 200, "first value");
            base.rows.get(0).rr = exchange(500);
            Expect.equal(model.getValueAt(0, col), 200, "still the cached value");
            base.changed(0);
            Expect.equal(model.getValueAt(0, col), 500, "refreshed after the row changed");
        });

        Harness.test("definitions can be saved and added back to a fresh model", () -> {
            String src = "return requestResponse.response() == null ? 0 : requestResponse.response().statusCode();";
            FakeModel base = new FakeModel();
            base.rows.add(new Row(new Object(), exchange(200)));
            CustomColumnModel model = new CustomColumnModel(base, source(base));
            Compiled<TableColumnFn> c = compiler().compileColumn(src);
            Expect.isTrue(c.ok(), "compiled: " + c.errors());
            model.add("Status", src, c.fn());

            List<CustomColumnState.Def> saved = model.definitions();
            Expect.equal(saved.size(), 1, "one definition");
            Expect.equal(saved.get(0).name(), "Status", "name saved");
            Expect.equal(saved.get(0).source(), src, "source saved");

            FakeModel base2 = new FakeModel();
            base2.rows.add(new Row(new Object(), exchange(404)));
            CustomColumnModel restored = new CustomColumnModel(base2, source(base2));
            Compiled<TableColumnFn> again = compiler().compileColumn(saved.get(0).source());
            Expect.isTrue(again.ok(), "recompiled: " + again.errors());
            int col = restored.add(saved.get(0).name(), saved.get(0).source(), again.fn());
            Expect.equal(restored.getColumnName(col), "Status", "name restored");
            Expect.equal(restored.getValueAt(0, col), 404, "value from the restored script");
        });

        Harness.test("a kept-but-not-run column says so without a function", () -> {
            FakeModel base = new FakeModel();
            base.rows.add(new Row(new Object(), exchange(200)));
            CustomColumnModel model = new CustomColumnModel(base, source(base));
            int col = model.addInactive("Status", "return 1;");
            Expect.isTrue(String.valueOf(model.getValueAt(0, col)).contains("not run"), "held back");
            Expect.equal(model.definitions().size(), 1, "still saved so it is not lost");
            Expect.equal(model.getValueAt(0, 0), "/x", "the ordinary column still reads");
        });

        Harness.test("a throwing script shows an error cell and the table still works", () -> {
            FakeModel base = new FakeModel();
            base.rows.add(new Row(new Object(), exchange(200)));
            CustomColumnModel model = new CustomColumnModel(base, source(base));
            Compiled<TableColumnFn> c = compiler().compileColumn("return 1 / 0;");
            Expect.isTrue(c.ok(), "compiled: " + c.errors());
            int col = model.add("Faulty", c.fn());
            String shown = String.valueOf(model.getValueAt(0, col));
            Expect.isTrue(shown.startsWith("script error"), "error cell: " + shown);
            Expect.equal(model.getValueAt(0, 0), "/x", "the ordinary column still reads");
        });

        Harness.test("a slow script is stopped and marked, not left holding the table", () -> {
            FakeModel base = new FakeModel();
            base.rows.add(new Row(new Object(), exchange(200)));
            CustomColumnModel model = new CustomColumnModel(base, source(base));
            Compiled<TableColumnFn> c = compiler().compileColumn("Thread.sleep(5000); return 1;");
            Expect.isTrue(c.ok(), "compiled: " + c.errors());
            int col = model.add("Slow", c.fn());
            String shown = String.valueOf(model.getValueAt(0, col));
            Expect.isTrue(shown.contains("script timed out"), "timeout cell: " + shown);
            Expect.equal(model.getValueAt(0, 0), "/x", "the ordinary column still reads");
        });
    }
}
