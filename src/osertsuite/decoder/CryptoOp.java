package osertsuite.decoder;

import java.util.List;
import java.util.Map;

/**
 * A cryptographic operation of the Decoder, which needs settings (a key, an algorithm) as well as data. Each is one
 * class, listed in {@link CryptoOps}; the window that asks for the settings is built from {@link #settings}, so a new operation
 * needs nothing else.
 */
interface CryptoOp {

    /** How a setting is asked for. */
    enum Kind { TEXT, MULTILINE, CHOICE }

    /** One setting: what it is called, how it is asked for, what it starts as, and for a choice what there is to choose from. */
    record Setting(String id, String label, Kind kind, String initial, List<String> choices) {
        static Setting text(String id, String label, String initial) { return new Setting(id, label, Kind.TEXT, initial, List.of()); }
        static Setting multiline(String id, String label) { return new Setting(id, label, Kind.MULTILINE, "", List.of()); }
        static Setting choice(String id, String label, String... choices) { return new Setting(id, label, Kind.CHOICE, choices[0], List.of(choices)); }
    }

    /** The name in the list, with the leading space of the list's style; without it, the name of the pane it makes. */
    String label();

    List<Setting> settings();

    /**
     * Apply the operation. {@code values} holds a value for every setting. Anything wrong with the data or the settings is said in the
     * failure's message, worded for the person using it; nothing else is thrown for input that can be wrong.
     */
    byte[] run(byte[] input, Map<String, String> values) throws Transforms.Failure;
}
