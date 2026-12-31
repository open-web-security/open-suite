package osertsuite.intruder;


import osertsuite.i18n.I18n;
import osertsuite.ui.Ui;

import javax.swing.*;
import java.awt.*;
import java.util.List;

/**
 * One payload set: a generator-type combo, the selected generator's
 * configuration panel, and a payload-processing panel beneath.
 */
public class PayloadSet extends JPanel {

    private final PayloadGenerator[] generators = {
            new SimpleListGenerator(),
            new RuntimeFileGenerator(),
            new CustomIteratorGenerator(),
            new CharacterSubstitutionGenerator(),
            new CaseSubstitutionGenerator(),
            new RecursiveGrepGenerator(),
            new CharacterBlocksGenerator(),
            new NumbersGenerator(),
            new DatesGenerator(),
            new BruteForcerGenerator(),
            new NullPayloadsGenerator(),
            new CharacterFrobberGenerator(),
            new BitFlipperGenerator(),
            new UsernameGenerator(),
            new EcbBlockShufflerGenerator(),
            new CopyOtherPayloadGenerator(),
    };

    private final JComboBox<String> typeCombo;
    /** The "Payload type" row, so the panel can put the counts under it. */
    private JPanel typeRow;
    private final JPanel cards = new JPanel(new CardLayout());
    private final PayloadProcessor processor = new PayloadProcessor();
    private Runnable onChange;

    public PayloadSet() {
        super();
        setOpaque(false);

        String[] labels = new String[generators.length];
        for (int i = 0; i < generators.length; i++) {
            labels[i] = generators[i].label().trim();
            final int idx = i;
            generators[i].onChange(() -> { if (onChange != null) onChange.run(); });
            cards.add(generators[i].config(), String.valueOf(idx));
        }
        cards.setOpaque(false);
        typeCombo = Ui.combo(labels);
        // Display names are translated; the model keeps the original names for saved configurations and callers.
        typeCombo.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean sel, boolean focus) {
                super.getListCellRendererComponent(l, v, i, sel, focus);
                setText(v == null ? "" : I18n.t(Ui.sentence(String.valueOf(v))));
                setFont(Ui.PLAIN);
                return this;
            }
        });
        typeCombo.addActionListener(e -> {
            showCard(typeCombo.getSelectedIndex());
            if (onChange != null) onChange.run();
        });

        this.typeRow = summary(Ui.label("0"), Ui.label("0"));
        JPanel config = Ui.section(I18n.t("Payload configuration"), I18n.t(generators[0].description()), cards);
        // The sentence under the heading says what the chosen type makes.
        description = text(config, I18n.t(generators[0].description()));
        setLayout(new BorderLayout());
        body = osertsuite.ui.Sections.column(0, osertsuite.ui.Sections.fill(typeRow), osertsuite.ui.Sections.fill(config),
                osertsuite.ui.Sections.fill(processor));
        add(body, BorderLayout.CENTER);
        showCard(0);
    }

    private JPanel body;

    /** Type, then the two counts: a 22px row and two of 20, 5px apart, 10px above the first rule. */
    private JPanel summary(javax.swing.JLabel payloadCount, javax.swing.JLabel requestCount) {
        JPanel p = osertsuite.ui.Sections.column(5,
                Ui.labelled(I18n.t("Payload type:"), PayloadsPanel.LABEL_WIDTH, typeCombo, 22),
                Ui.labelled(I18n.t("Payload count:"), PayloadsPanel.LABEL_WIDTH, payloadCount, 20),
                Ui.labelled(I18n.t("Request count:"), PayloadsPanel.LABEL_WIDTH, requestCount, 20));
        p.setBorder(Ui.pad(0, 10, 10, 10));
        return p;
    }

    /**
     * Put the panel's count rows directly under the type row, in the
     * order: position, type, then the two counts.
     */
    void setSummary(javax.swing.JLabel payloadCount, javax.swing.JLabel requestCount) {
        body.remove(typeRow);
        typeRow = summary(payloadCount, requestCount);
        body.add(osertsuite.ui.Sections.fill(typeRow), 0);
        revalidate();
    }

    private void showCard(int i) {
        ((CardLayout) cards.getLayout()).show(cards, String.valueOf(i));
        if (description != null) { description.setText(I18n.t(generators[i].description())); description.revalidate(); }
    }

    /** The sentence under the Payload configuration heading. */
    private javax.swing.JTextArea description;

    private static javax.swing.JTextArea text(java.awt.Container c, String text) {
        for (java.awt.Component k : c.getComponents()) {
            if (k instanceof javax.swing.JTextArea a && text.equals(a.getText())) return a;
            if (k instanceof java.awt.Container kc) { javax.swing.JTextArea a = text(kc, text); if (a != null) return a; }
        }
        return null;
    }

    private PayloadGenerator current() { return generators[typeCombo.getSelectedIndex()]; }

    public void onChange(Runnable r) { this.onChange = r; }

    public void setBase(List<String> base) { for (PayloadGenerator g : generators) g.setBase(base); }

    /** Raw payload count for this set, or -1 when unbounded. */
    public int count() { return current().count(); }

    /** Each payload as it will be sent, against what it was before the request's URL-encoding, where the two differ. */
    public java.util.Map<String, String> originals() { return originals(""); }

    public java.util.Map<String, String> originals(String base) {
        java.util.Map<String, String> out = new java.util.HashMap<>();
        for (String p : current().generate()) {
            String sent = processor.process(p, base), plain = processor.processPlain(p, base);
            if (sent != null && plain != null && !sent.equals(plain)) out.putIfAbsent(sent, plain);
        }
        return out;
    }

    /** Whether the payloads depend on the value of the position they go into. */
    public boolean usesBase() { return processor.usesBase(); }

    /** The number of the payload set this set copies, counted from 0, or -1 when it makes its own payloads. */
    public int copiesFrom() { return current().copiesFrom(); }

    /**
     * The payloads of the set this one copies, put through this set's processing rules, one for each, in the same order;
     * null where a rule dropped it, which leaves that request out of the attack.
     */
    public List<String> processCopied(List<String> copied, String base) {
        List<String> out = new java.util.ArrayList<>(copied.size());
        for (String p : copied) out.add(processor.process(p, base));
        return out;
    }

    /** Whether this set takes each payload from the answer to the one before. */
    public boolean isChain() { return current().chain("") != null; }

    /** What stops this set being used with the attack type, or is wrong with its settings; null when nothing is. */
    public String problem(AttackType type) { return current().problem(type); }

    /**
     * A new chain for one run of the attack, its payloads put through the processing rules. The rules read their
     * panel, so each payload is processed on the event thread; a rule that drops a payload ends the chain.
     */
    public PayloadChain chain(String base) {
        PayloadChain inner = current().chain(base);
        return inner == null ? null : processed(inner, base);
    }

    private PayloadChain processed(PayloadChain inner, String base) {
        return new PayloadChain() {
            @Override public String first() { return processed(inner.first()); }
            @Override public String next(osertsuite.core.HttpMessage answer) { return processed(inner.next(answer)); }
            @Override public int limit() { return inner.limit(); }
            @Override public PayloadChain again() { return PayloadSet.this.processed(inner.again(), base); }
            private String processed(String raw) {
                if (raw == null) return null;
                String[] out = new String[1];
                try {
                    if (javax.swing.SwingUtilities.isEventDispatchThread()) out[0] = processor.process(raw, base);
                    else javax.swing.SwingUtilities.invokeAndWait(() -> out[0] = processor.process(raw, base));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                } catch (Exception e) { return null; }
                return out[0];
            }
        };
    }

    /** The processed payloads this set will contribute to an attack. */
    public List<String> payloads() { return payloads(""); }

    /** The processed payloads for a position whose own value in the request is {@code base}. */
    public List<String> payloads(String base) {
        List<String> raw = current().generate();
        java.util.List<String> out = new java.util.ArrayList<>(raw.size());
        for (String p : raw) {
            String processed = processor.process(p, base);
            if (processed != null) out.add(processed); // null = a skip rule dropped it
        }
        return out;
    }
}
