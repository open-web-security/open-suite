package osertsuite.intruder;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.table.DefaultTableModel;

/**
 * Intruder results exported as CSV must neutralise spreadsheet formula
 * prefixes in untrusted text while keeping numeric counts unprefixed.
 */
public final class ResultsCsvTest {

    public void run() {
        Harness.suite("intruder CSV export");

        Harness.test("neutralises formula payloads and preserves numeric columns", () -> {
            DefaultTableModel model = new DefaultTableModel(new Object[]{"Item", "Payload", "Length", "=GrepHeader"}, 0) {
                @Override public Class<?> getColumnClass(int c) {
                    return (c == 0 || c == 2) ? Integer.class : String.class;
                }
            };
            model.addRow(new Object[]{1, "=cmd|'/C calc'!A0", -1, "@SUM(1+1)"});
            model.addRow(new Object[]{2, "+2+3", 512, null});

            String[] lines = ResultsWindow.formatCsv(model).split("\n");
            Expect.equal(lines.length, 3, "header + two rows");
            Expect.equal(lines[0], "Item,Payload,Length,'=GrepHeader", "header formula neutralised");
            Expect.equal(lines[1], "1,'=cmd|'/C calc'!A0,-1,'@SUM(1+1)", "formula payload and comment neutralised, numeric kept");
            Expect.equal(lines[2], "2,'+2+3,512,", "plus trigger neutralised and null handled cleanly");
        });
    }
}
