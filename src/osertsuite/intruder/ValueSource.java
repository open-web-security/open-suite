package osertsuite.intruder;


import osertsuite.i18n.I18n;
import osertsuite.ui.Ui;

import javax.swing.*;
import java.awt.Component;
import java.util.ArrayList;
import java.util.List;

/**
 * The "operate on" and "format of original data" choices that payload types working on one value share:
 * the value of the payload position or a string typed here, read as it is or as ASCII hex.
 */
final class ValueSource {

    private final JRadioButton fromPosition = Ui.radio(I18n.t("base value of payload position"), true);
    private final JRadioButton fromString = Ui.radio(I18n.t("specific string:"), false);
    private final JTextField literal = Ui.field("", 24);
    private final JRadioButton asLiteral = Ui.radio(I18n.t("literal value"), true);
    private final JRadioButton asHex = Ui.radio(I18n.t("ASCII hex"), false);

    /** {@code onChange} is called whenever a choice or the typed string changes. */
    ValueSource(Runnable onChange) {
        ButtonGroup source = new ButtonGroup();
        source.add(fromPosition); source.add(fromString);
        ButtonGroup format = new ButtonGroup();
        format.add(asLiteral); format.add(asHex);
        for (AbstractButton b : new AbstractButton[]{fromPosition, fromString, asLiteral, asHex}) b.addActionListener(e -> onChange.run());
        Ui.onEdit(literal, onChange);
    }

    /** A panel of these controls with the payload type's own {@code choices} under them. */
    JPanel panel(Component... choices) {
        List<Component> all = new ArrayList<>(List.of(
                Ui.label(I18n.t("operate on:")), fromPosition, Ui.row(fromString, literal),
                Ui.label(I18n.t("format of original data:")), Ui.row(asLiteral, asHex)));
        all.addAll(List.of(choices));
        return Ui.vbox(all.toArray(new Component[0]));
    }

    /** The values to work on: the typed string, or the base values of the payload position. */
    List<String> values(List<String> base) { return fromString.isSelected() ? List.of(literal.getText()) : base; }

    /** Whether the values are ASCII hex. */
    boolean hex() { return asHex.isSelected(); }

    /** Work on this typed string, read as hex or not. For tests, which cannot type into the field. */
    void use(String text, boolean hex) {
        fromString.setSelected(true);
        literal.setText(text);
        (hex ? asHex : asLiteral).setSelected(true);
    }
}
