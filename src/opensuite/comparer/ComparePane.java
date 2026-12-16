package opensuite.comparer;

import opensuite.ui.Ui;

import javax.swing.*;
import java.awt.*;

/**
 * A text pane of the compare window whose long lines either wrap to the width of the pane or run on, with a bar to scroll them
 * sideways. A text pane wraps always on its own; this is the ordinary way of letting it choose.
 */
final class ComparePane extends JTextPane {
    private boolean wrap = true;

    ComparePane() {
        setFont(Ui.PLAIN);
        setEditable(false);
    }

    /** Wrap long lines to the pane's width, or not. */
    void setWrap(boolean wrap) {
        if (this.wrap == wrap) return;
        this.wrap = wrap;
        revalidate();
        repaint();
    }

    boolean wraps() { return wrap; }

    @Override public boolean getScrollableTracksViewportWidth() {
        if (wrap) return super.getScrollableTracksViewportWidth();
        // Not wrapping, the pane is as wide as its longest line, and never narrower than the view so that a short line's colour fills it.
        return getParent() instanceof JViewport v && getUI().getPreferredSize(this).width <= v.getWidth();
    }

    @Override public void setSize(Dimension d) {
        if (!wrap && getParent() instanceof JViewport v && d.width < v.getWidth()) d.width = v.getWidth();
        super.setSize(d);
    }
}
