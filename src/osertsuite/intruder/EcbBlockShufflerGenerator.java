package osertsuite.intruder;


import osertsuite.i18n.I18n;
import osertsuite.ui.Ui;

import javax.swing.*;
import java.awt.Component;
import java.util.ArrayList;
import java.util.List;

/**
 * Rearranges the blocks of a value. In ECB mode every block is encrypted on its own, so moving whole
 * blocks around moves the plain text they hold in the same way; testing an application with a
 * rearranged token shows whether it notices. A partial block at the end stays where it is.
 */
class EcbBlockShufflerGenerator extends AbstractGenerator {

    /** Block size of AES and most block ciphers, in bytes. */
    static final int DEFAULT_BLOCK_SIZE = 16;

    /** Most characters all the payloads of one generate call may hold together: they are kept in memory until the attack. */
    static final long MAX_PAYLOAD_CHARS = 10_000_000L;

    /** The ways of rearranging on offer, in the order shown; the first is chosen to begin with. */
    private static final List<Rearrangement> WAYS = List.of(new SwapBlocks(), new AllBlockOrders());

    private final ValueSource source = new ValueSource(this::fire);
    private final JTextField blockSize = Ui.shortField(String.valueOf(DEFAULT_BLOCK_SIZE));
    private final JRadioButton[] ways = new JRadioButton[WAYS.size()];
    private final JPanel panel;

    EcbBlockShufflerGenerator() {
        ButtonGroup group = new ButtonGroup();
        for (int i = 0; i < WAYS.size(); i++) {
            ways[i] = Ui.radio(osertsuite.i18n.I18n.t(Ui.sentence(WAYS.get(i).label())), i == 0);
            ways[i].addActionListener(e -> fire());
            group.add(ways[i]);
        }
        fireOnEdit(blockSize);
        List<Component> choices = new ArrayList<>(List.of(Ui.row(Ui.label(I18n.t("block size (bytes):")), Ui.natural(blockSize)), Ui.label(I18n.t("rearrange by:"))));
        choices.addAll(List.of(ways));
        panel = source.panel(choices.toArray(new Component[0]));
    }

    private int size() {
        try { return Integer.parseInt(blockSize.getText().trim()); } catch (NumberFormatException e) { return 0; }
    }

    private Rearrangement way() {
        for (int i = 0; i < ways.length; i++) if (ways[i].isSelected()) return WAYS.get(i);
        return WAYS.get(0);
    }

    @Override public String label() { return " ECB block shuffler"; }
    @Override public String description() { return "Moves the blocks of an encrypted value around, to see whether the application notices a token whose blocks were rearranged."; }
    @Override public JComponent config() { return panel; }
    /** What {@link #generate} makes; nothing for a setting {@link #problem} refuses, so a value too long to work on is never built just to be counted. */
    @Override public int count() { return problem(null) != null ? 0 : generate().size(); }

    @Override public List<String> generate() {
        PayloadCollector out = new PayloadCollector(CAP, MAX_PAYLOAD_CHARS);
        for (String s : source.values(base)) {
            BlockValue v = BlockValue.of(s, source.hex(), size());
            if (v != null) way().make(v, out);
            if (out.full()) break;
        }
        return out.payloads();
    }

    @Override public String problem(AttackType type) {
        if (size() < 1) return osertsuite.i18n.I18n.t("ECB block shuffler: the block size must be a whole number of bytes, at least 1.");
        Rearrangement way = way();
        long room = MAX_PAYLOAD_CHARS;                        // what is left for the payloads of the values still to be looked at
        for (String s : source.values(base)) {
            if (!source.hex() && !BlockValue.oneBytePerChar(s))
                return osertsuite.i18n.I18n.t("ECB block shuffler: a value has a character that is more than one byte; use ASCII hex for such a value.");
            BlockValue v = BlockValue.of(s, source.hex(), size());
            if (v == null) return osertsuite.i18n.I18n.t("ECB block shuffler: a value to work on is not an even number of hex digits.");
            String why = way.problem(v);
            if (why != null) return osertsuite.i18n.I18n.t("ECB block shuffler: {0}", why);
            // Every different value is made unless it is all one block, and at least one fewer than there are blocks; so a value
            // too long for that many copies is refused before the blocks are even compared.
            long each = Math.max(1, v.chars());
            boolean fewBlocks = v.count() - 1 <= room / each;
            long made = fewBlocks ? way.count(v) : v.allEqual() ? 0 : Long.MAX_VALUE;
            if (made > room / each)
                return osertsuite.i18n.I18n.t("ECB block shuffler: the values are too long to rearrange their blocks that many ways; use a larger block size.");
            room -= made * each;
        }
        return null;
    }
}
