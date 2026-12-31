package osertsuite.ui;

import osertsuite.i18n.I18n;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.Settings;
import osertsuite.proxy.BrowserFlags;
import osertsuite.proxy.RenderBrowser;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsConfiguration;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.HierarchyEvent;
import java.awt.image.BufferedImage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The message editor's Render view: a response as a browser shows it.
 *
 * <p>The page is drawn by {@link RenderBrowser} and shown here as a picture,
 * which is replaced whenever what the page shows changes. The picture is not
 * a page: nothing in it can be clicked or typed into. Only a view that is on
 * screen has a page open: a view that is hidden, by another tab of the editor
 * or of the window, lets its page and its picture go and asks for them again
 * when it is next looked at.
 */
final class RenderView extends JPanel {
    /** A response body past this is not handed to the browser. */
    private static final int MAX_BODY = 20 * 1024 * 1024;
    private static final String WAIT = "wait", PICTURE = "picture";

    /** One page is drawn at a time, for all the editors. */
    private static final ExecutorService DRAWING = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "osertsuite-render-view");
        t.setDaemon(true);
        return t;
    });

    /** How a page is drawn: by the browser, or by a stand-in in the tests. */
    interface Drawer { RenderBrowser.Shot draw(RenderBrowser.Page page, Settings settings) throws RenderBrowser.Unavailable; }
    static volatile Drawer drawer = RenderBrowser::render;

    /**
     * The last picture a view showed, as the PNG the browser sent, and what it was a picture of. Going back to a
     * view shows it as it was: the page is not drawn again, so nothing it names is fetched again and none of its
     * scripts run again, and the picture is the one that was looked at before.
     */
    private record Kept(String key, byte[] png, double scale, int held) {}

    /** The kept pictures of all the views, least lately shown first. Used on the event thread only. */
    private static final java.util.LinkedHashMap<RenderView, Kept> KEPT = new java.util.LinkedHashMap<>(16, 0.75f, true);
    private static long keptBytes;
    /** What the kept pictures may take together; past it the least lately shown are let go, and drawn again when next looked at. */
    static long keepBudget = 16L << 20;

    /** The bytes the kept pictures take now. */
    static long keptBytes() { return keptBytes; }

    /** Whether this view has a picture kept. */
    boolean hasKept() { return KEPT.containsKey(this); }

    private void keep(String key, RenderBrowser.Shot shot) {
        forgetKept();
        if (shot.png == null || shot.png.length > keepBudget) return;
        KEPT.put(this, new Kept(key, shot.png, shot.scale, shot.held));
        keptBytes += shot.png.length;
        for (java.util.Iterator<Kept> it = KEPT.values().iterator(); keptBytes > keepBudget && it.hasNext(); ) {
            keptBytes -= it.next().png().length;
            it.remove();
        }
    }

    private void forgetKept() {
        Kept was = KEPT.remove(this);
        if (was != null) keptBytes -= was.png().length;
    }

    private final CardLayout cards = new CardLayout();
    private final JPanel body = new JPanel(cards);
    /** Says that the page is on its way, or that there is none to show. */
    private final JLabel waiting = Ui.label("");
    private final Picture picture = new Picture();
    private final JScrollPane pictureScroll = Ui.scroll(picture);
    private final Timer resized;
    /** Says that the page named things that were not fetched, and offers to fetch them for this view. */
    private final JPanel notice = new JPanel(new BorderLayout(8, 0));
    private final JLabel noticeText = Ui.label("");
    /** Whether this view fetches what its page names although the setting does not, and whether its notice was put away. */
    private boolean loadHere, putAway;
    /** How many requests the picture shown was without. */
    private int held;

    private Settings settings;
    private HttpService service;
    private HttpMessage request, response;
    /** What the view shows or is having drawn: the response, the width and the settings it was asked under. */
    private String shown;
    /** The page the view has open in the browser, or is having opened. */
    private RenderBrowser.Page page;
    /** When a page was last asked for again because the browser closed under it. */
    private long lostAt;

    RenderView() {
        super(new BorderLayout());
        waiting.setHorizontalAlignment(SwingConstants.CENTER);
        waiting.setForeground(Theme.MUTED);
        JPanel wait = new JPanel(new BorderLayout());
        wait.setBackground(Theme.CONTENT);
        wait.add(waiting, BorderLayout.CENTER);
        pictureScroll.setBorder(null);
        pictureScroll.getViewport().setBackground(Theme.CONTENT);
        body.add(wait, WAIT);
        body.add(pictureScroll, PICTURE);
        add(body, BorderLayout.CENTER);
        JButton load = Ui.button(I18n.t("Load them"), I18n.t("Fetch what this page names, for this view only. The setting is not changed."));
        load.addActionListener(e -> { loadHere = true; showNotice(0); refresh(); });
        JButton close = Ui.button(I18n.t("Dismiss"), I18n.t("Hide this notice"));
        close.addActionListener(e -> { putAway = true; showNotice(held); });
        JPanel buttons = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.RIGHT, 8, 0));
        buttons.setOpaque(false);
        buttons.add(load);
        buttons.add(close);
        // The page's own colour, as under other rows of buttons: an ordinary button is filled and outlined in the
        // surface colour, so on a bar of that colour the dark theme shows its label alone.
        notice.setBackground(Theme.BG);
        notice.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Ui.GRID), BorderFactory.createEmptyBorder(4, 8, 4, 8)));
        noticeText.setForeground(Theme.MUTED);
        notice.add(noticeText, BorderLayout.CENTER);
        notice.add(buttons, BorderLayout.EAST);
        notice.setVisible(false);
        add(notice, BorderLayout.NORTH);
        setBorder(BorderFactory.createLineBorder(Ui.GRID));

        // A page is laid out for the width it is given, so a view made wider or narrower is drawn again.
        resized = new Timer(300, e -> refresh());
        resized.setRepeats(false);
        addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent e) { if (response != null) resized.restart(); }
        });
        addHierarchyListener(e -> {
            if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) == 0) return;
            if (looking()) refresh(); else release();
            // A window put away as an icon still counts as showing: the page is let go then, and asked for again after.
            java.awt.Window in = SwingUtilities.getWindowAncestor(this);
            if (in != window) {
                if (window != null) window.removeWindowStateListener(iconified);
                window = in;
                if (window != null) window.addWindowStateListener(iconified);
            }
        });
    }

    private java.awt.Window window;

    /** Taken out of its window, the view no longer listens to it: the window would hold it, and its response, for good. */
    @Override public void removeNotify() {
        // Leaving tells the hierarchy listener, which still finds the window and would listen to it again: taken off after.
        super.removeNotify();
        // Gone from its window for good (its tab closed): its picture goes with it. Not when its tab is only being moved.
        if (!TabArranger.reparenting()) forgetKept();
        if (window != null) window.removeWindowStateListener(iconified);
        window = null;
    }
    private final java.awt.event.WindowStateListener iconified = e -> { if (looking()) refresh(); else release(); };

    /** Whether the view is on screen: showing, in a window that has not been put away as an icon. */
    private boolean looking() {
        if (!isShowing()) return false;
        java.awt.Window in = SwingUtilities.getWindowAncestor(this);
        return !(in instanceof java.awt.Frame f) || (f.getExtendedState() & java.awt.Frame.ICONIFIED) == 0;
    }

    /** The response to show, with the request that brought it and where it came from. */
    void show(Settings settings, HttpService service, HttpMessage request, HttpMessage response) {
        this.settings = settings;
        this.service = service;
        this.request = request;
        // Another response is another page: what was chosen for the last is not chosen for it.
        if (response != this.response) { loadHere = false; putAway = false; }
        this.response = response;
        refresh();
    }

    /** Another view of the editor is being looked at: nothing of the response is kept here. */
    void clear() {
        response = null;
        request = null;
        service = null;
        release();
    }

    /** Let go of the page and its picture. Nothing is held until the view is looked at again. */
    private void release() {
        resized.stop();
        showNotice(0);
        if (page != null) { page.cancel(); page = null; }
        shown = null;
        picture.set(null, 1);
    }

    /** Whether there is anything to draw a page into, beside the scroll bar. */
    boolean room() {
        return body.getWidth() - pictureScroll.getVerticalScrollBar().getPreferredSize().width > 0 && body.getHeight() > 0;
    }

    private void refresh() {
        if (response == null || !looking()) return;
        // Room is kept for the scroll bar, so that it does not push the page sideways.
        int width = body.getWidth() - pictureScroll.getVerticalScrollBar().getPreferredSize().width;
        if (width <= 0 || body.getHeight() <= 0) {
            // Not laid out yet: looked at once more when it has been. A view that is laid out and still has no room
            // is not asked again and again; it is drawn when its size changes.
            SwingUtilities.invokeLater(() -> { if (shown == null && room()) refresh(); });
            return;
        }
        boolean fetch = loadHere || settings != null && settings.getBool("render.allowHttp", false);
        boolean noSandbox = settings != null && settings.getBool(BrowserFlags.NO_SANDBOX, false);
        double scale = scale();
        // By what the response says, not which one it is: the editor changes a message in place.
        String key = java.util.Arrays.hashCode(response.raw()) + "|" + response.length() + "|" + System.identityHashCode(request) + "|" + service
                + "|" + width + "@" + scale + "|" + fetch + "|" + noSandbox;
        if (key.equals(shown)) return;
        if (page != null) { page.cancel(); page = null; }
        shown = key;
        if (!RenderBrowser.shows(response)) { failed((String) null); return; }
        if (response.body().length > MAX_BODY) { failed("The response is larger than is drawn (" + (MAX_BODY >> 20) + " MB)."); return; }
        // Looked at before, as it is now: shown as it was then, without asking the browser again.
        Kept had = KEPT.get(this);
        java.awt.image.BufferedImage before = had != null && had.key().equals(key) ? RenderBrowser.picture(had.png()) : null;
        if (before != null) {
            picture.set(before, had.scale());
            showNotice(had.held());
            pictureScroll.getViewport().setViewPosition(new java.awt.Point(0, 0));
            cards.show(body, PICTURE);
            return;
        }
        String url = RenderBrowser.addressOf(service, request);
        // A response with nowhere it came from still has to stand somewhere for the browser to show it.
        // The page is given the response as it is now: the editor may change its own while the page is open.
        RenderBrowser.Page opened = new RenderBrowser.Page(url == null ? "http://response.invalid/" : url, response.copy(), width, scale, fetch);
        // The page stays open while the view looks at it, and says so each time it has changed.
        boolean[] changed = { false };
        // Only the latest is kept for the event thread: pictures do not pile up behind it while it is busy.
        java.util.concurrent.atomic.AtomicReference<RenderBrowser.Shot> latest = new java.util.concurrent.atomic.AtomicReference<>();
        opened.watch(shot -> {
            if (latest.getAndSet(shot) != null) return;
            SwingUtilities.invokeLater(() -> {
                RenderBrowser.Shot now = latest.getAndSet(null);
                if (page != opened || now == null) return;
                changed[0] = true;
                picture.set(now.image, now.scale);
                showNotice(now.held);
                keep(key, now);
            });
        });
        // A page the browser closed under is asked for again, unless that has only just happened.
        // One that brought its own part of the browser down would do so again, and is not.
        opened.whenLost(own -> SwingUtilities.invokeLater(() -> {
            if (page != opened) return;
            opened.cancel();
            page = null;
            long now = System.currentTimeMillis();
            if (own || now - lostAt < 10_000) { failed(own ? "The browser does not show this response." : null); return; }
            lostAt = now;
            shown = null;
            refresh();
        }));
        page = opened;
        if (picture.image == null) { waiting.setText(I18n.t("Loading…")); waiting.setToolTipText(null); cards.show(body, WAIT); }
        Settings st = settings;
        DRAWING.execute(() -> {
            RenderBrowser.Shot shot = null;
            RenderBrowser.Unavailable why = null;
            try { shot = drawer.draw(opened, st); }
            catch (RenderBrowser.Unavailable e) { why = e; }
            catch (RuntimeException e) { why = null; }
            RenderBrowser.Shot got = shot;
            RenderBrowser.Unavailable not = why;
            SwingUtilities.invokeLater(() -> {
                if (page != opened) { opened.cancel(); return; }   // the view has moved on, or is hidden
                if (got == null) { opened.cancel(); page = null; failed(not); return; }
                // A later picture that is already here is not put back to the first.
                if (!changed[0]) { picture.set(got.image, got.scale); showNotice(got.held); keep(key, got); }
                pictureScroll.getViewport().setViewPosition(new java.awt.Point(0, 0));
                cards.show(body, PICTURE);
            });
        });
    }

    /** No page is shown for this response. Why is in the tip, for whoever looks for it. */
    private void failed(RenderBrowser.Unavailable why) {
        failed(why == null ? null
                : why.page ? "The browser does not show this response."
                : why.sandbox ? "The system does not permit the browser's sandbox. See Settings > Tools > Browser."
                : !RenderBrowser.available() ? "No browser is installed. Settings > Tools > Browser installs one."
                : "The browser could not be started.");
    }

    private void failed(String why) {
        picture.set(null, 1);
        showNotice(0);
        waiting.setText("Could not render");
        waiting.setToolTipText(why);
        cards.show(body, WAIT);
    }

    /** Shows the notice for a picture that was drawn without {@code count} requests, or hides it when there were none. */
    private void showNotice(int count) {
        held = count;
        boolean show = count > 0 && !putAway;
        if (show) noticeText.setText(count == 1 ? "1 resource was not loaded." : count + " resources were not loaded.");
        notice.setVisible(show);
    }

    /** Screen dots to a unit of the window's own measure: 1 on an ordinary display, 2 on a dense one. */
    private double scale() {
        GraphicsConfiguration gc = getGraphicsConfiguration();
        double s = gc == null ? 1 : gc.getDefaultTransform().getScaleX();
        return s < 1 ? 1 : s;
    }

    /** The picture of a page, at the size the page was laid out for. */
    private static final class Picture extends JComponent implements Scrollable {
        private BufferedImage image;
        private double scale = 1;

        void set(BufferedImage image, double scale) {
            if (this.image != null && this.image != image) this.image.flush();
            this.image = image;
            this.scale = scale;
            revalidate();
            repaint();
        }

        @Override public Dimension getPreferredSize() {
            return image == null ? new Dimension(0, 0)
                    : new Dimension((int) Math.round(image.getWidth() / scale), (int) Math.round(image.getHeight() / scale));
        }

        @Override protected void paintComponent(Graphics g) {
            if (image == null) return;
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                Dimension d = getPreferredSize();
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g2.drawImage(image, 0, 0, d.width, d.height, null);
            } finally { g2.dispose(); }
        }

        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) { return 40; }
        @Override public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
            return Math.max(40, (orientation == SwingConstants.VERTICAL ? visible.height : visible.width) - 40);
        }
        @Override public boolean getScrollableTracksViewportWidth() { return false; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }
}
