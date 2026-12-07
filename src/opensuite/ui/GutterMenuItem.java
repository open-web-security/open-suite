package opensuite.ui;

import javax.swing.*;
import java.awt.*;

/**
 * A menu row with its mark drawn in the left margin. The point of
 * it: the row's text stays on the same edge as rows without a mark, rather
 * than every row's text moving right to make room.
 */
public class GutterMenuItem extends JMenuItem {
    private final Icon mark;

    public GutterMenuItem(String text, Icon mark) {
        super(text);
        this.mark = mark;
    }

    @Override protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        if (mark == null) return;
        int left = getInsets().left;
        int x = Math.max(0, (left - mark.getIconWidth()) / 2);
        int y = (getHeight() - mark.getIconHeight()) / 2;
        mark.paintIcon(this, g, x, y);
    }
}
