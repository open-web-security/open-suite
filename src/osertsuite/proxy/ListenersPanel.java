package osertsuite.proxy;


import osertsuite.i18n.I18n;
import osertsuite.core.SuiteContext;
import osertsuite.ui.Ui;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import java.awt.*;

/**
 * Add, edit, start and stop proxy listeners, laid out as
 * an Add / Edit / Remove column at the left of the table, the listeners
 * themselves across it, and the CA certificate actions beneath.
 */
public class ListenersPanel extends JPanel {

    private final ProxyServer server;
    private final Model model = new Model();
    private final JTable table = new JTable(model);

    public ListenersPanel(SuiteContext ctx, ProxyServer server) {
        super();
        this.server = server;
        setLayout(new BorderLayout());
        setOpaque(false);

        Ui.styleTable(table);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        // running, interface, invisible, redirect, certificate, TLS, HTTP/2: fixed widths
        Ui.exactWidths(table, 60, 96, 60, 120, 119, 179, 84);
        table.getColumnModel().getColumn(2).setCellRenderer(new Ui.TickRenderer());

        JButton add = Ui.button(I18n.t("Add"), I18n.t("Add a proxy listener"));
        JButton edit = Ui.button(I18n.t("Edit"), I18n.t("Edit the selected listener"));
        JButton remove = Ui.button(I18n.t("Remove"), I18n.t("Remove the selected listener"));
        add.addActionListener(e -> addListener());
        edit.addActionListener(e -> editSelected());
        remove.addActionListener(e -> removeSelected());
        table.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                // A double click anywhere but the Running box opens the editor.
                if (e.getClickCount() == 2 && table.columnAtPoint(e.getPoint()) != 0) editSelected();
            }
        });
        Ui.sizedAlike(87, add, edit, remove);

        JButton importExport = Ui.button(I18n.t("Import / export CA certificate"),
                I18n.t("Export this installation's CA certificate, or import a CA store"));
        JButton regenerate = Ui.button(I18n.t("Regenerate CA certificate"),
                I18n.t("Replace the CA certificate; clients that trusted the previous certificate must trust the new one"));
        importExport.addActionListener(e -> CertificateActions.importExport(this, ctx, server));
        regenerate.addActionListener(e -> CertificateActions.regenerate(this, ctx, server));
        Ui.sized(importExport, 208);
        Ui.sized(regenerate, 187);
        // The widths above are for one font; in a wider one of the same size they would cut the words.
        Ui.wholeWords(add, edit, remove);
        Ui.wholeWords(importExport);
        Ui.wholeWords(regenerate);
        JPanel caRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        caRow.setOpaque(false);
        caRow.add(importExport);
        caRow.add(Box.createHorizontalStrut(5));
        caRow.add(regenerate);

        add(osertsuite.ui.Sections.column(0,
                osertsuite.ui.Sections.besideTable(Ui.buttonColumn(add, edit, remove), osertsuite.ui.Sections.withArrow(Ui.scroll(table), 720, 150)),
                osertsuite.ui.Sections.gap(15),
                osertsuite.ui.Sections.text(I18n.t("Every installation of OSERT Suite creates a CA certificate of its own, which Proxy listeners use to set up TLS connections. Export it for use in another tool or installation, or import one to use in its place.")),
                osertsuite.ui.Sections.gap(15),
                caRow), BorderLayout.CENTER);

        server.onListenersChanged(() -> model.fireTableDataChanged());

    }

    private void addListener() {
        ProxyListener l = ListenerDialog.show(this, null, I18n.t("Add proxy listener"));
        if (l == null) return;
        for (ProxyListener existing : server.listeners()) {
            if (existing.port == l.port) {
                JOptionPane.showMessageDialog(this, I18n.t("A listener already exists on port {0}.", l.port),
                        I18n.t("Proxy listeners"), JOptionPane.INFORMATION_MESSAGE);
                return;
            }
        }
        server.listeners().add(l);
        startOrSay(l);
        model.fireTableDataChanged();
        table.setRowSelectionInterval(model.getRowCount() - 1, model.getRowCount() - 1);
    }

    private void editSelected() {
        int i = table.getSelectedRow();
        if (i < 0 || i >= server.listeners().size()) return;
        ProxyListener current = server.listeners().get(i);
        ProxyListener edited = ListenerDialog.show(this, current, I18n.t("Edit proxy listener"));
        if (edited == null) return;
        // Rebind: the port or the address may have changed under it.
        // A listener that could not start is tried again once its port or
        // address is changed: that change is how the user puts it right.
        boolean wasRunning = current.running;
        boolean moved = current.port != edited.port || !current.bindHost().equals(edited.bindHost())
                || current.bind != edited.bind;
        server.stop(current);
        server.listeners().set(i, edited);
        if (wasRunning || moved) startOrSay(edited);
        model.fireTableDataChanged();
        table.setRowSelectionInterval(i, i);
    }

    /** Starts the listener and, when it cannot start, says why instead of leaving the box silently empty. */
    private void startOrSay(ProxyListener l) {
        if (server.start(l)) return;
        JOptionPane.showMessageDialog(this, I18n.t("Failed to start proxy service on {0}. Check whether another service is already using this port.", l.interfaceLabel()),
                I18n.t("Proxy listeners"), JOptionPane.ERROR_MESSAGE);
    }

    private void removeSelected() {
        int i = table.getSelectedRow();
        if (i < 0 || i >= server.listeners().size()) return;
        server.stop(server.listeners().get(i));
        server.listeners().remove(i);
        model.fireTableDataChanged();
        int n = model.getRowCount();
        if (n > 0) table.setRowSelectionInterval(Math.min(i, n - 1), Math.min(i, n - 1));
    }

    private class Model extends AbstractTableModel {
        private final String[] cols = {"Running", "Interface", "Invisible", "Redirect",
                                       "Certificate", "TLS Protocols", "Support HTTP/2"};
        @Override public int getRowCount() { return server.listeners().size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }
        @Override public Class<?> getColumnClass(int c) {
            return (c == 0 || c == 2 || c == 6) ? Boolean.class : String.class;
        }
        // Only Running is changed in the table; the rest is set in the listener's dialog.
        @Override public boolean isCellEditable(int r, int c) { return c == 0; }

        @Override public Object getValueAt(int r, int c) {
            ProxyListener l = server.listeners().get(r);
            return switch (c) {
                case 0 -> l.running;
                case 1 -> l.interfaceLabel();
                case 2 -> l.invisible;
                case 3 -> l.redirectLabel();
                case 4 -> I18n.t(l.certLabel());
                case 5 -> I18n.t(l.tlsLabel());
                default -> l.http2;
            };
        }

        @Override public void setValueAt(Object v, int r, int c) {
            ProxyListener l = server.listeners().get(r);
            if (c == 0) {
                if (Boolean.TRUE.equals(v)) startOrSay(l); else server.stop(l);
            }
            fireTableRowsUpdated(r, r);
        }
    }
}
