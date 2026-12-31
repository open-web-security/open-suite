package osertsuite.ui;

import osertsuite.core.Settings;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * The character set the message editors show a message's text in, as Settings > Interface > Character sets chooses.
 *
 * <p>A message is held as the bytes that came over the wire, and what the editor shows is those bytes read in a character set. A
 * set the bytes are not valid in would replace their bad sequences with a substitute, and an edit would then write the substitutes
 * back into the message. So whatever the choice, a message whose bytes are not valid in the set it names is shown in ISO-8859-1, where
 * every byte is one character and nothing is changed.
 */
public final class MessageCharset {

    private MessageCharset() {}

    /** The settings keys: the choice, and the name for the choice of a specific set. */
    public static final String MODE_KEY = "editor.charset", NAME_KEY = "editor.charset.name";

    /** The choices. */
    public static final String AUTO = "auto", PLATFORM = "platform", RAW = "raw", SPECIFIC = "specific";

    /** The set the page shows for a specific choice before one is picked. */
    public static final String DEFAULT_NAME = "UTF-8";

    /** The set "the platform default" is: the interface's own, which does not follow the machine. */
    public static final Charset PLATFORM_CHARSET = StandardCharsets.UTF_8;

    /**
     * The set to show a message in.
     *
     * @param mode     the choice: {@link #AUTO} (the set the message's headers declare, if its bytes are valid in it), {@link #PLATFORM},
     *                 {@link #RAW} (every byte one character) or {@link #SPECIFIC}; anything else is {@link #AUTO}
     * @param name     the set {@link #SPECIFIC} names; one that is not a set, or is not given, is {@link #AUTO}
     * @param declared the set the message declares, or null
     * @param bytes    the message
     */
    public static Charset of(String mode, String name, String declared, byte[] bytes) {
        Charset wanted = switch (mode == null ? AUTO : mode) {
            case RAW -> StandardCharsets.ISO_8859_1;
            case PLATFORM -> PLATFORM_CHARSET;
            case SPECIFIC -> named(name);
            default -> null;
        };
        if (wanted == null) wanted = named(declared);
        if (wanted == null) return StandardCharsets.ISO_8859_1;
        return validIn(wanted, bytes) ? wanted : StandardCharsets.ISO_8859_1;
    }

    /** The set under these settings. */
    public static Charset of(Settings settings, String declared, byte[] bytes) {
        if (settings == null) return of(AUTO, null, declared, bytes);
        return of(settings.get(MODE_KEY, AUTO), settings.get(NAME_KEY, DEFAULT_NAME), declared, bytes);
    }

    private static Charset named(String name) {
        if (name == null || name.isBlank()) return null;
        try { return Charset.forName(name.strip()); } catch (RuntimeException e) { return null; }
    }

    /** Whether the bytes are valid in the set: every one of them decodes, with none replaced. ISO-8859-1 takes all bytes. */
    static boolean validIn(Charset cs, byte[] bytes) {
        if (cs.equals(StandardCharsets.ISO_8859_1)) return true;
        try {
            cs.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes));
            return true;
        } catch (CharacterCodingException | RuntimeException e) {
            return false;
        }
    }
}
