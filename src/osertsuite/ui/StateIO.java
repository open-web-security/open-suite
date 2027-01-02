package osertsuite.ui;

import osertsuite.i18n.I18n;

import osertsuite.core.*;

import javax.swing.*;
import java.io.*;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Save and restore the project as a single zip. */
public final class StateIO {
    private StateIO() {}

    /** Project file extension. */
    public static final String EXT = ".osertsuite";
    /** The extensions project files had under the suite's earlier names; such a file still opens where it is. */
    public static final java.util.List<String> OLD_EXTS = java.util.List.of(".osuite", ".otrap");

    /** Whether a file name is a project file's, under the present extension or an earlier one. */
    public static boolean isProjectName(String name) {
        if (name == null) return false;
        String n = name.toLowerCase(java.util.Locale.ROOT);
        if (n.endsWith(EXT)) return true;
        for (String old : OLD_EXTS) if (n.endsWith(old)) return true;
        return false;
    }

    /** A timestamped default project name, matching the startup dialog. */
    public static String defaultProjectFileName() {
        return "project-" + java.time.LocalDateTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + EXT;
    }

    private static File withExtension(File f) {
        if (isProjectName(f.getName())) return f;
        return new File(f.getParentFile(), f.getName() + EXT);
    }

    public static void saveDialog(SuiteContext ctx, java.awt.Component parent) {
        FileChooser fc = new FileChooser();
        fc.setAsksToReplace(false);   // asked below, once the name has its ending
        fc.setDialogTitle("save state");
        // Reuse the project file this session is bound to; otherwise pre-fill a
        // timestamped name (like the startup "new project" option does), so a
        // temporary session never has to have a name typed from scratch.
        if (ctx.projectFile() != null) fc.setSelectedFile(ctx.projectFile());
        else fc.setSelectedFile(new File(defaultProjectFileName()));
        if (fc.showSaveDialog(parent) != JFileChooser.APPROVE_OPTION) return;
        File f = withExtension(fc.getSelectedFile());
        if (f.exists()) {
            int r = JOptionPane.showConfirmDialog(parent,
                    "This file already exists. Overwrite it?", "confirm", JOptionPane.YES_NO_OPTION);
            if (r != JOptionPane.YES_OPTION) return;
        }
        try {
            saveOrBind(ctx, f, SaveOptions.fromSettings(ctx));
            ctx.setProjectFile(f);   // bind the session, so later saves reuse it
            ctx.alert("suite", "state saved to " + f.getName());
        } catch (Exception e) {
            JOptionPane.showMessageDialog(parent, I18n.t("An error occurred: {0}", e.getMessage()),
                    I18n.t("Error"), JOptionPane.ERROR_MESSAGE);
        }
    }

    /** Project > Import project file: add another project's history and issues to the one that is open. */
    public static void importDialog(SuiteContext ctx, java.awt.Component parent) {
        JFileChooser fc = new osertsuite.ui.FileChooser();
        fc.setDialogTitle("Import project file");
        if (fc.showOpenDialog(parent) != JFileChooser.APPROVE_OPTION) return;
        final File file = fc.getSelectedFile();
        Imported[] in = { null };
        inBackground(parent, I18n.t("Import project file"), file, () -> { in[0] = importProject(ctx, file); return in[0].entries(); }, n -> {
            String said = I18n.t("Added {0} history items and {1} issues from {2}.", n, in[0].issues(), file.getName())
                    + (in[0].unreadable() == 0 ? "" : " " + I18n.t("{0} items could not be read and were left out.", in[0].unreadable()));
            ctx.alert("suite", said);
            JOptionPane.showMessageDialog(parent, said + "\n\n" + I18n.t("Not imported: its settings, scope, tasks, session rules, tool tabs, Organizer items, WebSocket messages, "
                    + "and the requests its audits sent."), I18n.t("Import project file"), JOptionPane.INFORMATION_MESSAGE);
        });
    }

    /** What an import added, items to the history and issues that were not known here, and how many items were too damaged to add. */
    public record Imported(int entries, int issues, int unreadable) {}

    /**
     * Add the history and the issues of the project in {@code file} to the one that is open. The file is only read. The open
     * project keeps its own file, settings and scope, and what is added goes to that file as anything recorded does. The
     * requests of the other project's audits are left out: they are kept in memory only, up to a limit, and would push out the
     * open project's own.
     */
    public static Imported importProject(SuiteContext ctx, File file) throws Exception {
        File open = ctx.projectFile();
        // Also under another name of its own, such as a hard link.
        if (sameFile(file, open) || open != null && open.exists() && file.exists() && java.nio.file.Files.isSameFile(file.toPath(), open.toPath())) throw new IOException(I18n.t("This is the project that is open."));
        if (!ProjectStore.looksLikeStore(file))
            throw new IOException(I18n.t("This is not a project file, or one of an older version. Open an older one once and it can be imported."));
        try (ProjectStore other = ProjectStore.reading(file.toPath(), 8L * 1024 * 1024)) {
            java.util.LinkedHashMap<Integer, LogEntry> byNumber = new java.util.LinkedHashMap<>();
            byte[][] snapshot = { null };
            readHistory(other, byNumber, snapshot);
            // Everything that can be wrong with the other project's state is found before anything is added here.
            List<osertsuite.core.Issue> found = snapshot[0] == null ? List.of() : issuesIn(snapshot[0]);
            List<LogEntry> theirs = new ArrayList<>();
            long bytes = 0;
            for (LogEntry e : byNumber.values()) if (!osertsuite.core.ProjectOptions.AUDIT_TOOL.equals(e.tool())) { theirs.add(e); bytes += e.bytes(); }
            File at = open == null ? null : open.getAbsoluteFile().getParentFile();
            if (at != null && !fits(bytes, at.getUsableSpace(), at.getTotalSpace()))
                throw new IOException(I18n.t("There is not enough free space on the disk of the open project to add {0} to it.", ProjectSizeDialog.human(bytes)));
            int[] unreadable = { 0 };
            int added = 0;
            // No save in between: one that writes the file out afresh would leave out what came in since it began.
            synchronized (SAVE_LOCK) {
                ctx.store().join(() -> theirs.stream().map(LogEntry::adopted).filter(e -> { if (e == null) unreadable[0]++; return e != null; }).iterator());
                for (osertsuite.core.Issue i : found) {
                    osertsuite.core.Issue known = ctx.existingIssue(i);
                    if (ctx.addIssue(i)) added++;
                    else if (known != null) {
                        known.addLocations(i);
                        if (known.comment().isBlank()) known.setComment(i.comment());
                    }
                }
            }
            ctx.siteMapReloaded(ctx.store().all());
            ctx.issuesChanged();
            ctx.touch();
            return new Imported(theirs.size() - unreadable[0], added, unreadable[0]);
        }
    }

    /** Whether this much can be added with some room left, for what is recorded meanwhile. A disk the system says nothing of has a size of 0. */
    static boolean fits(long bytes, long free, long size) { return size <= 0 || bytes + 64L * 1024 * 1024 <= free; }

    /** The issues a project's state holds, as ones of elsewhere. Each is looked at here: a damaged file may hold anything in their place. */
    private static List<osertsuite.core.Issue> issuesIn(byte[] snapshot) throws Exception {
        List<?> held = readSessionState(snapshot).issues();
        List<osertsuite.core.Issue> out = new ArrayList<>();
        try {
            if (held != null) for (Object o : held) {
                if (o == null) continue;
                osertsuite.core.Issue i = (osertsuite.core.Issue) o;
                i.dedupeKey();
                i.severity().label();
                i.confidence().label();
                i.comesFrom("Imported");
                i.locations();
                out.add(i);
            }
        } catch (RuntimeException e) {
            throw new IOException(I18n.t("The issues in this project file are damaged, so nothing was imported."), e);
        }
        return out;
    }

    // One writer at a time: the autosave timer, a finished scan and an explicit
    // save can all ask for a write, and none may interleave with another.
    private static final Object SAVE_LOCK = new Object();
    private static volatile boolean autosaving;
    private static volatile long savedStamp = -1;   // the session change stamp the file holds

    /**
     * What a write keeps. The session's own project is written with
     * {@link #fromSettings}; a saved copy can narrow it further.
     */
    public static final class SaveOptions {
        /** Only history entries and issues inside the target scope. */
        public boolean inScopeOnly;
        /** The tools whose history is kept, by tool tag; null keeps every tool. */
        public java.util.Set<String> tools;
        /** Keep the scan cards from the dashboard. */
        public boolean includeTasks = true;
        /** Keep the full body of audit probe responses. */
        public boolean keepAuditBodies;
        /** Largest response body kept, in bytes; 0 for no cap. */
        public int bodyCapBytes;

        /** The options the project's settings ask for. */
        public static SaveOptions fromSettings(SuiteContext ctx) {
            SaveOptions o = new SaveOptions();
            o.keepAuditBodies = osertsuite.core.ProjectOptions.keepAuditBodies(ctx.settings());
            o.bodyCapBytes = osertsuite.core.ProjectOptions.bodyCapBytes(ctx.settings());
            return o;
        }
    }

    /**
     * Save the session to the project file it is bound to, in the background,
     * if anything has changed since the file was last written. Does nothing for
     * a temporary session or while another autosave runs. A failure is reported
     * once in the event log; a success is silent apart from {@code onSaved},
     * which gets the file's size in bytes on the event thread.
     */
    public static void autosave(SuiteContext ctx, java.util.function.LongConsumer onSaved) {
        File f = ctx.projectFile();
        if (f == null || autosaving) return;
        final long stamp = ctx.changeStamp();
        if (stamp == savedStamp) return;
        autosaving = true;
        Thread t = new Thread(() -> {
            try {
                save(ctx, f);
                savedStamp = stamp;
                if (onSaved != null) {
                    final long size = f.length();
                    SwingUtilities.invokeLater(() -> onSaved.accept(size));
                }
            } catch (Exception e) {
                ctx.alert("suite", "Could not save the project to " + f.getName() + ": " + e.getMessage());
            } finally {
                autosaving = false;
            }
        }, "project-autosave");
        t.setDaemon(true);
        t.start();
    }

    /**
     * A restart (a scale or theme change replaces this JVM) writes the session
     * to its project file first, exactly as exiting does; without this,
     * everything since the last autosave was lost on the way past. A temporary
     * session with no project file has nothing to write.
     */
    public static void saveBeforeRestart(SuiteContext ctx) {
        File project = ctx.projectFile();
        if (project == null) return;
        try {
            save(ctx, project);
        } catch (Exception e) {
            Debug.error("could not save the project before restarting", e);
            ctx.alert("suite", "could not save the project before restarting: "
                    + e.getMessage() + "; unsaved work will be lost");
        }
    }

    public static void autosave(SuiteContext ctx) { autosave(ctx, null); }

    /** Write the session to {@code file} with the options its settings ask for. */
    public static void save(SuiteContext ctx, File file) throws IOException {
        save(ctx, file, SaveOptions.fromSettings(ctx));
    }

    /**
     * Write the session to {@code file}. When the session is already recording
     * into this file (a v7 project opened or created this run), saving is cheap:
     * the history is already on disk per exchange, so only a fresh session-state
     * snapshot is appended and flushed. Otherwise the project is written to a new
     * single-file store beside its final name and atomic-moved into place, so a
     * crash part-way through never leaves a truncated project behind.
     */
    public static void save(SuiteContext ctx, File file, SaveOptions options) throws IOException {
        final SaveOptions o = options == null ? SaveOptions.fromSettings(ctx) : options;
        synchronized (SAVE_LOCK) {
            ProjectStore live = ctx.store().diskStore();
            if (live != null && sameFile(live.path().toFile(), file)) {
                // Bound v7 project: the entries are already appended as they were
                // recorded; a save is just the small mutable session state plus fsync.
                live.appendSnapshot(sessionStateBytes(ctx, o));
                live.sync();
                // Every changed snapshot leaves the one before it as dead space. Once that is a good part of
                // the file, write the file out afresh, as is done when a bloated project is opened.
                long dead = live.deadSnapshotBytes();
                if (dead > 8L * 1024 * 1024 && dead > live.size() / 4) {
                    try { bindNew(ctx, file, o); }
                    catch (IOException e) { Debug.error("could not compact the project file", e); }
                }
                return;
            }
            File tmp = new File(file.getParentFile(), file.getName() + ".saving");
            ProjectStore target = new ProjectStore(tmp.toPath(), 32L * 1024 * 1024);
            try {
                writeAllTo(ctx, target, o);
                target.sync();
            } finally {
                try { target.close(); } catch (IOException ignore) {}
            }
            try {
                java.nio.file.Files.move(tmp.toPath(), file.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                java.nio.file.Files.move(tmp.toPath(), file.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally {
                tmp.delete();
            }
        }
    }

    /**
     * Save to {@code file}: a cheap snapshot when the session is already bound to
     * it, otherwise write the project there and bind the session to it (a Save As
     * onto a new file), so from then on its saves are cheap too.
     */
    public static void saveOrBind(SuiteContext ctx, File file, SaveOptions options) throws IOException {
        ProjectStore live = ctx.store().diskStore();
        if (live != null && sameFile(live.path().toFile(), file)) save(ctx, file, options);
        else bindNew(ctx, file, options);
    }

    private static boolean sameFile(File a, File b) {
        if (a == null || b == null) return false;
        try { return a.getCanonicalFile().equals(b.getCanonicalFile()); }
        catch (IOException e) { return a.getAbsoluteFile().equals(b.getAbsoluteFile()); }
    }

    /**
     * Create a new single-file project at {@code file} and bind the session to
     * it, so from now on every exchange is appended to this file as it is
     * recorded and saving is a cheap snapshot flush. Any traffic recorded before
     * the project was chosen is migrated into the new file.
     */
    public static void bindNew(SuiteContext ctx, File file, SaveOptions options) throws IOException {
        final SaveOptions o = options == null ? SaveOptions.fromSettings(ctx) : options;
        synchronized (SAVE_LOCK) {
            // The project the name already holds, if any, is put aside until the new
            // one is whole. A new project starts empty even if the name was reused,
            // but a write that fails part way (a full disk, a tool's state that will
            // not be written) must leave the project that was there in its place,
            // not an empty or half-written file.
            File previous = new File(file.getParentFile(), file.getName() + ".saving");
            if (file.exists()) {
                java.nio.file.Files.move(file.toPath(), previous.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            ProjectStore store = null;
            List<LogEntry> migrated = new ArrayList<>();
            List<WebSocketMessage> frames = new ArrayList<>();
            boolean written = false;
            try {
                store = new ProjectStore(file.toPath(), 32L * 1024 * 1024);
                for (LogEntry e : ctx.store().all()) {
                    boolean drop = !o.keepAuditBodies && osertsuite.core.ProjectOptions.AUDIT_TOOL.equals(e.tool());
                    LogEntry rec = e.writtenTo(store, drop, o.bodyCapBytes);
                    store.append(ProjectStore.ENTRY, rec.indexBytes());
                    migrated.add(rec);
                }
                for (WebSocketMessage m : ctx.wsStore().all()) {
                    WebSocketMessage rec = m.writtenTo(store);
                    store.append(ProjectStore.WS, rec.indexBytes());
                    frames.add(rec);
                }
                store.append(ProjectStore.SNAPSHOT, sessionStateBytes(ctx, o));
                store.sync();
                written = true;
            } finally {
                if (!written) {
                    // Take the half-written file away and put the last project back.
                    if (store != null) try { store.close(); } catch (IOException ignore) {}
                    file.delete();
                    try {
                        java.nio.file.Files.move(previous.toPath(), file.toPath(),
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException ignored) { /* nothing was there to put back */ }
                }
            }
            previous.delete();
            ctx.wsStore().useStore(store);
            ctx.wsStore().replaceAll(frames);
            ctx.store().useStore(store);
            if (!migrated.isEmpty()) ctx.store().replaceAll(migrated);
        }
    }

    /** The small mutable session state a snapshot record holds (everything but the history). */
    static byte[] sessionStateBytes(SuiteContext ctx, SaveOptions o) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ObjectOutputStream oos = new ObjectOutputStream(baos);
        oos.writeObject(ctx.scope());
        java.util.Map<String, String> carried = projectSettings(ctx.settings().snapshot());
        // The installation's mark, signed over the settings it vouches for.
        carried.put(INSTALL_ID, mark(ctx.settings(), carried));
        oos.writeObject(carried);
        oos.writeObject(ctx.sessions().snapshot());
        oos.writeObject(ctx.organizer().snapshot());
        List<osertsuite.core.Issue> issues = new ArrayList<>();
        for (osertsuite.core.Issue i : ctx.issues()) {
            if (o.inScopeOnly && !ctx.scope().isInScope(i.service(), i.path())) continue;
            issues.add(i);
        }
        oos.writeObject(issues);
        java.util.LinkedHashMap<String, java.io.Serializable> toolStates = new java.util.LinkedHashMap<>();
        for (osertsuite.core.ToolModule t : ctx.tools()) {
            java.io.Serializable s = t.saveState();
            if (s != null) toolStates.put(t.name(), s);
        }
        oos.writeObject(toolStates);
        oos.writeObject(o.includeTasks ? new ArrayList<>(ctx.taskSnapshots()) : new ArrayList<>());
        oos.flush();
        return baos.toByteArray();
    }

    /**
     * Write every live entry (filtered by scope and tool, bodies slimmed) and a
     * session-state snapshot into {@code target}. The live entries are copied,
     * not moved, so the running session is never disturbed. WebSocket frames
     * are copied whole, like the history.
     */
    static void writeAllTo(SuiteContext ctx, ProjectStore target, SaveOptions o) throws IOException {
        for (LogEntry e : ctx.store().all()) {
            if (o.tools != null && !o.tools.contains(e.tool())) continue;
            if (o.inScopeOnly && !ctx.scope().isInScope(e)) continue;
            boolean drop = !o.keepAuditBodies && osertsuite.core.ProjectOptions.AUDIT_TOOL.equals(e.tool());
            LogEntry rec = e.writtenTo(target, drop, o.bodyCapBytes);
            target.append(ProjectStore.ENTRY, rec.indexBytes());
        }
        for (WebSocketMessage m : ctx.wsStore().all()) {
            WebSocketMessage rec = m.writtenTo(target);
            target.append(ProjectStore.WS, rec.indexBytes());
        }
        target.append(ProjectStore.SNAPSHOT, sessionStateBytes(ctx, o));
    }

    /**
     * Open a project, routing to the single-file store format or, for a file
     * saved by an older build, the previous zip format.
     */
    public static int restore(SuiteContext ctx, File file) throws Exception {
        opening = file;
        installId(ctx.settings());
        if (ProjectStore.looksLikeStore(file)) return openV7(ctx, file);
        int n = restoreV6(ctx, file);
        // Migrate the old zip format to the single-file store in place and bind
        // the session to it, so the project opens disk-backed from now on and its
        // saves are the cheap incremental kind.
        try { bindNew(ctx, file, SaveOptions.fromSettings(ctx)); }
        catch (IOException e) { Debug.error("could not migrate project to the single-file format", e); }
        return n;
    }

    /**
     * Read the history out of a project file without opening it as the project:
     * nothing in the running project changes. The store is handed to
     * {@code keep} and must stay open for as long as the items are looked at,
     * since their bodies are read from it when wanted.
     */
    public static List<LogEntry> readHistory(File file, java.util.function.Consumer<java.io.Closeable> keep) throws Exception {
        if (!ProjectStore.looksLikeStore(file)) throw new IOException("Not an OSERT Suite project file.");
        ProjectStore store = ProjectStore.reading(file.toPath(), 8L * 1024 * 1024);
        keep.accept(store);
        java.util.LinkedHashMap<Integer, LogEntry> byNumber = new java.util.LinkedHashMap<>();
        readHistory(store, byNumber, null);
        return new ArrayList<>(byNumber.values());
    }

    /** Read the history of a project file into {@code byNumber}, and the last state it holds into {@code snapshot} unless that is null. */
    private static void readHistory(ProjectStore store, java.util.Map<Integer, LogEntry> byNumber, byte[][] snapshot) throws IOException {
        store.scan((type, offset, data) -> {
            try {
                if (type == ProjectStore.ENTRY) {
                    LogEntry le = LogEntry.fromIndex(data, store);
                    byNumber.put(le.number(), le);
                } else if (type == ProjectStore.TOMBSTONE) {
                    byNumber.remove(((data[0] & 0xFF) << 24) | ((data[1] & 0xFF) << 16) | ((data[2] & 0xFF) << 8) | (data[3] & 0xFF));
                } else if (type == ProjectStore.SNAPSHOT && snapshot != null) {
                    snapshot[0] = data;
                }
            } catch (Exception ex) {
                Debug.error("skipping a project record at " + offset + " that could not be read", ex);
            }
        }, false);   // read-only: looking at a file must not cut it
    }

    /**
     * Open a v7 single-file project: scan the record log to rebuild the history
     * index (reading only the small index records, seeking over the bodies) and
     * the latest session-state snapshot, then keep recording into the same file.
     */
    static int openV7(SuiteContext ctx, File file) throws Exception {
        ProjectStore store = new ProjectStore(file.toPath(), 32L * 1024 * 1024);
        java.util.LinkedHashMap<Integer, LogEntry> byNumber = new java.util.LinkedHashMap<>();
        List<WebSocketMessage> frames = new ArrayList<>();
        byte[][] snapshot = { null };
        int[] refused = { 0 };
        store.scan((type, offset, data) -> {
            try {
                if (type == ProjectStore.ENTRY) {
                    LogEntry le = LogEntry.fromIndex(data, store);
                    byNumber.put(le.number(), le);
                } else if (type == ProjectStore.TOMBSTONE) {
                    int n = ((data[0] & 0xFF) << 24) | ((data[1] & 0xFF) << 16)
                            | ((data[2] & 0xFF) << 8) | (data[3] & 0xFF);
                    byNumber.remove(n);
                } else if (type == ProjectStore.WS) {
                    frames.add(WebSocketMessage.fromIndex(data, store));
                } else if (type == ProjectStore.SNAPSHOT) {
                    snapshot[0] = data;
                }
            } catch (InvalidClassException ice) {
                // One record holding something a project file has no business holding:
                // nothing of it was created, so it is left out and the rest still opens.
                refused[0]++;
                Debug.error("skipped a project record at " + offset + " that contains a class not allowed in project files", ice);
            } catch (Exception ex) {
                Debug.error("skipping a corrupt project record at " + offset, ex);
            }
        });
        // The settings block is all or nothing: it is decoded in full, with
        // its casts, before anything live is touched. A block of the wrong
        // shape (right classes, wrong types, or simply truncated) refuses
        // the file here, where refusing costs nothing; applied later, after
        // the store and history were replaced, the same failure would leave
        // the user's running session holding the bad file's history.
        SessionState state = null;
        if (snapshot[0] != null) {
            try {
                state = readSessionState(snapshot[0]);
            } catch (Exception e) {
                try { store.close(); } catch (IOException ignore) {}
                throw e;
            }
        }
        if (refused[0] > 0) {
            ctx.alert("suite", refused[0] + (refused[0] == 1 ? " record" : " records") + " in this project file contained data "
                    + "that is not allowed in project files and " + (refused[0] == 1 ? "was" : "were") + " excluded.");
        }
        List<LogEntry> entries = new ArrayList<>(byNumber.values());
        ctx.store().useStore(store);   // keep recording into this same file
        ctx.wsStore().useStore(store); // the WebSocket frames too
        ctx.setRestoring(true);
        try {
            ctx.store().replaceAll(entries);
            ctx.wsStore().replaceAll(frames);
            if (state != null) applySessionState(ctx, state);
            int max = 0;
            for (LogEntry le : entries) max = Math.max(max, le.number());
            LogEntry.setCounter(max);
            ctx.scopeChanged();
            ctx.siteMapReloaded(entries);
        } finally {
            ctx.setRestoring(false);
        }
        // Reclaim dead space (superseded index records, tombstoned bodies, old
        // snapshots) by rewriting the file compactly when it has grown well past
        // the live data, so a long-churning project does not bloat without bound.
        if (shouldCompact(file, entries)) {
            try { bindNew(ctx, file, SaveOptions.fromSettings(ctx)); }
            catch (IOException e) { Debug.error("compaction on open failed", e); }
        }
        return entries.size();
    }

    /** True when {@code file} holds enough dead space to be worth rewriting on open. */
    private static boolean shouldCompact(File file, List<LogEntry> entries) {
        long live = 0;
        for (LogEntry e : entries) live += e.bytes();
        long size = file.length();
        // Only for files large enough to matter, and only when more than half is dead.
        return size > 16L * 1024 * 1024 && size > live * 2 + 4L * 1024 * 1024;
    }

    // ---- trust (Settings > Suite > Startup behavior > Unrecognized project files) ----

    /** Marks the installation that saved a project; it travels in the file with the other settings. */
    public static final String INSTALL_ID = "suite.installId";
    public static final String ALWAYS_TRUST = "startup.trustProjects";
    private static final java.util.Set<String> TRUSTED_ONCE = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** This installation's mark, made the first time it is asked for. */
    public static String installId(osertsuite.core.Settings s) {
        String id = s.get(INSTALL_ID, "");
        if (id.isEmpty()) { id = java.util.UUID.randomUUID().toString(); s.set(INSTALL_ID, id); }
        return id;
    }

    /** The owner chose to trust this file for the open that follows. */
    public static void trustOnce(File f) { if (f != null) TRUSTED_ONCE.add(f.getAbsolutePath()); }

    private static volatile File opening;

    /** Whether the settings a file brings are taken as they are: it was saved here, or the owner trusts it. */
    static boolean trusted(SuiteContext ctx, java.util.Map<String, String> saved) {
        File f = opening;
        boolean once = f != null && TRUSTED_ONCE.remove(f.getAbsolutePath());
        if (once || ctx.settings().getBool(ALWAYS_TRUST, true)) return true;
        String theirs = saved == null ? null : saved.get(INSTALL_ID);
        return theirs != null && java.security.MessageDigest.isEqual(
                theirs.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                mark(ctx.settings(), saved).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** This installation's signing key for its marks. It never goes into a project file ("suite." settings stay here). */
    public static final String INSTALL_SECRET = "suite.installSecret";

    /**
     * The mark a project file saved here carries: a keyed hash, with a secret
     * that never leaves this installation, over the settings it carries. A mark
     * copied from one of our files onto other settings does not match them, so
     * a file cannot claim to be ours by quoting our mark.
     */
    static String mark(osertsuite.core.Settings s, java.util.Map<String, String> settings) {
        String secret = s.get(INSTALL_SECRET, "");
        if (secret.isEmpty()) {
            byte[] k = new byte[32];
            new java.security.SecureRandom().nextBytes(k);
            secret = java.util.HexFormat.of().formatHex(k);
            s.set(INSTALL_SECRET, secret);
        }
        java.util.TreeMap<String, String> sorted = new java.util.TreeMap<>();
        if (settings != null) for (var e : settings.entrySet())
            if (e.getKey() != null && !e.getKey().equals(INSTALL_ID)) sorted.put(e.getKey(), e.getValue() == null ? "" : e.getValue());
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(java.util.HexFormat.of().parseHex(secret), "HmacSHA256"));
            for (var e : sorted.entrySet()) {
                // Each part with its length, so no two maps read the same.
                for (String part : new String[]{ e.getKey(), e.getValue() }) {
                    byte[] b = part.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    mac.update(java.nio.ByteBuffer.allocate(4).putInt(b.length).array());
                    mac.update(b);
                }
            }
            return "2:" + java.util.HexFormat.of().formatHex(mac.doFinal());
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * What an untrusted file may still set: only what describes the project
     * itself. Everything that could make this machine do something (services,
     * paths, the browser, upstream proxies, hotkeys, session rules) stays as it is here.
     */
    static java.util.Map<String, String> harmless(java.util.Map<String, String> saved) {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        if (saved == null) return out;
        for (java.util.Map.Entry<String, String> e : saved.entrySet()) {
            String k = e.getKey();
            if (k == null) continue;
            if (k.startsWith("project.") || k.equals(ProjectOptionsKeys.LOG_OUT_OF_SCOPE) || k.equals(ProjectOptionsKeys.OUT_OF_SCOPE_CHOICE)
                    || k.equals(ProjectOptionsKeys.SCOPE_ADVANCED)) out.put(k, e.getValue());
        }
        return out;
    }

    /**
     * The blocks with an "Override options for this project only" switch, by
     * the prefix their settings share. Each is a user-level block: its values
     * go into a project file, and come out of one, only while its switch is on.
     */
    static final String[] OVERRIDABLE = { "auth.", "upstream.", "socks.", "tls.client.", "oast." };

    /**
     * The settings that belong to a project, by the prefix they share: the
     * ones the settings pages mark "Project setting". Only these go into a
     * project file and only these come out of one. Everything else is a user
     * setting and stays with the installation: the REST API, the interface,
     * updates, folders for temporary files and performance logs, extensions.
     * A setting added later is a user setting until its prefix is put here, so
     * a file from elsewhere can never switch on something nobody thought of.
     */
    static final String[] PROJECT_SETTINGS = {
            "project.", "scope.", "proxy.", "repeater.", "http.", "timeout.", "dns.", "tls.", "tasks.",
            "auth.", "upstream.", "socks.", "oast.",        // only while their override switch is on, see OVERRIDABLE
            "browser.gpu", "browser.log" };

    /**
     * Settings inside those families that stay with the installation all the
     * same: they are marked "User setting" (the certificate authorities this
     * user trusts, Java's own TLS switches, whether interception starts on),
     * or they are about this computer and not the project (a hint already
     * read, a folder or file on this disk).
     */
    static final String[] STAYS_HERE = {
            "tls.ca.", "tls.java.", "proxy.intercept.", "repeater.introHidden", "browser.logFolder" };

    /**
     * Settings no settings file carries, in or out, whichever kind of file it is. They are this user's own decisions about what is
     * trusted and what code may run here: which scripts are switched on, the programs and libraries extensions run with, the REST
     * API and its keys, the certificate authorities trusted, whether project files are trusted, the browser's protections, whether
     * a shown page may fetch. A user makes them in the application, where what they allow is in view; a file from someone else
     * cannot make them instead.
     */
    static final String[] NOT_FROM_A_FILE = {
            "ext.", "rest.", "mcp.", "logging.", "tls.ca.", "tls.java.", "suite.install",
            "startup.trustProjects", "browser.noSandbox", "browser.relaxSecurity", "render.allowHttp" };

    /**
     * Whether a settings file may carry this setting. Besides {@link #NOT_FROM_A_FILE}, a setting that names a place on this
     * computer (a folder, a directory, a file, a path) may not: where things are read from and written to here is not for a file
     * from elsewhere to say.
     */
    public static boolean fromAFile(String key) {
        if (key == null) return false;
        for (String prefix : NOT_FROM_A_FILE) if (key.startsWith(prefix)) return false;
        return !namesAPlace(key);
    }

    /** Whether the last word of a setting's name is folder, dir, file or path ("browser.dataFolder", "temp.dir"); "ui.profile" is not one. */
    static boolean namesAPlace(String key) {
        String last = key.substring(key.lastIndexOf('.') + 1);
        for (String word : new String[]{"folder", "dir", "file", "path"}) {
            if (last.equals(word)) return true;
            if (last.endsWith(Character.toUpperCase(word.charAt(0)) + word.substring(1))) return true;
        }
        return false;
    }

    /** The settings a project file carries: the project's own, less the overridable blocks whose switch is off. */
    static java.util.Map<String, String> projectSettings(java.util.Map<String, String> all) {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        if (all == null) return out;
        for (java.util.Map.Entry<String, String> e : all.entrySet()) {
            String k = e.getKey();
            boolean dropped = staysHere(k);
            if (!dropped) for (String prefix : OVERRIDABLE) {
                if (k.startsWith(prefix) && !"true".equals(all.get(prefix + "overrideProject"))) { dropped = true; break; }
            }
            if (!dropped) out.put(k, e.getValue());
        }
        return out;
    }

    /** Whether a setting is the installation's and not the project's. The saving installation's mark travels, to be recognised. */
    static boolean staysHere(String key) {
        if (key == null) return true;
        if (key.equals(INSTALL_ID)) return false;
        for (String prefix : STAYS_HERE) if (key.startsWith(prefix)) return true;
        for (String prefix : PROJECT_SETTINGS) if (key.startsWith(prefix)) return false;
        return true;
    }

    private static final class ProjectOptionsKeys {
        static final String LOG_OUT_OF_SCOPE = osertsuite.core.ProjectOptions.LOG_OUT_OF_SCOPE;
        static final String OUT_OF_SCOPE_CHOICE = osertsuite.core.ProjectOptions.OUT_OF_SCOPE_CHOICE;
        static final String SCOPE_ADVANCED = osertsuite.core.ProjectOptions.SCOPE_ADVANCED;
    }

    /**
     * The user's own values for the project settings, as they were before a
     * project file was opened: a key with no value had none. Settings are kept
     * in the user's store as they change, so without this a project's settings
     * would stay behind once it is closed and become the next project's.
     */
    private static java.util.Map<String, String> beforeProject;

    /** Whether a key is one of a project's settings, which a project file sets and closing it takes back. */
    private static boolean projectKey(String k) {
        return k != null && !k.equals(INSTALL_ID) && !k.equals(INSTALL_SECRET) && !staysHere(k);
    }

    /** Note the user's own project settings before a file's are put over them; only the first file opened counts. */
    private static synchronized void rememberUserSettings(osertsuite.core.Settings s) {
        if (beforeProject != null) return;
        java.util.Map<String, String> m = new java.util.HashMap<>();
        for (String k : s.keys()) if (projectKey(k)) m.put(k, s.get(k, null));
        beforeProject = m;
    }

    /**
     * The project is closing (after it has been saved): put the user's own
     * project settings back as they were before it opened, so none of the
     * project's stays in the user's store.
     */
    public static synchronized void closeProject(SuiteContext ctx) {
        if (beforeProject == null) return;
        osertsuite.core.Settings s = ctx.settings();
        for (String k : s.keys()) if (projectKey(k) && !beforeProject.containsKey(k)) s.remove(k);
        for (var e : beforeProject.entrySet()) {
            if (e.getValue() == null) s.remove(e.getKey());
            else if (!e.getValue().equals(s.get(e.getKey(), null))) s.set(e.getKey(), e.getValue());
        }
        beforeProject = null;
    }

    /** Restore a file's settings and session rules, in full if it is trusted and pared down if not. */
    static void applySettings(SuiteContext ctx, java.util.Map<String, String> settings,
                                      osertsuite.session.SessionManager.State session) {
        rememberUserSettings(ctx.settings());
        boolean trusted = trusted(ctx, settings);
        ctx.setProjectTrusted(trusted);   // for the tools, whose states are put back after this
        if (trusted) {
            // The mark of the installation that saved it is theirs, not ours.
            // A block the file does not override is left out, so this user's own values for it stand.
            java.util.Map<String, String> all = settings == null ? null : projectSettings(settings);
            if (all != null) all.remove(INSTALL_ID);
            ctx.settings().restore(all);
            if (session != null) ctx.sessions().restore(session);
        } else {
            ctx.settings().restore(harmless(settings));
            ctx.alert("suite", "This project file was saved by another installation and is not trusted: its history, scope and "
                    + "issues were loaded; its settings and session handling rules were not applied (Settings > Suite > Startup behavior).");
        }
        installId(ctx.settings());
    }

    /** A decoded session-state snapshot (everything but the history). */
    private record SessionState(Scope scope, java.util.Map<String, String> settings,
                                osertsuite.session.SessionManager.State session,
                                java.util.List<osertsuite.organizer.OrganizerItem> organizer,
                                java.util.List<osertsuite.core.Issue> issues,
                                java.util.Map<String, java.io.Serializable> toolStates,
                                java.util.List<osertsuite.core.ScanTask.Snapshot> tasks) {}

    /** Decode a session-state snapshot, casts and all, without applying any of it. */
    @SuppressWarnings("unchecked")
    static SessionState readSessionState(byte[] block) throws Exception {
        try (ObjectInputStream ois = ProjectObjectFilter.forSnapshot(new ByteArrayInputStream(block))) {
            return new SessionState(
                    (Scope) ois.readObject(),
                    (java.util.Map<String, String>) ois.readObject(),
                    (osertsuite.session.SessionManager.State) ois.readObject(),
                    (java.util.List<osertsuite.organizer.OrganizerItem>) ois.readObject(),
                    (java.util.List<osertsuite.core.Issue>) ois.readObject(),
                    (java.util.Map<String, java.io.Serializable>) ois.readObject(),
                    (java.util.List<osertsuite.core.ScanTask.Snapshot>) ois.readObject());
        }
    }

    /** Apply a session-state snapshot (everything but the history) to the context. */
    static void applySessionState(SuiteContext ctx, byte[] block) throws Exception {
        applySessionState(ctx, readSessionState(block));
    }

    /** Apply an already decoded snapshot to the context. */
    static void applySessionState(SuiteContext ctx, SessionState state) {
        Scope scope = state.scope();
        java.util.Map<String, String> settings = state.settings();
        osertsuite.session.SessionManager.State session = state.session();
        java.util.List<osertsuite.organizer.OrganizerItem> organizer = state.organizer();
        java.util.List<osertsuite.core.Issue> issues = state.issues();
        java.util.Map<String, java.io.Serializable> toolStates = state.toolStates();
        java.util.List<osertsuite.core.ScanTask.Snapshot> tasks = state.tasks();
        if (scope != null) {
            ctx.scope().include().clear();
            ctx.scope().include().addAll(scope.include());
            ctx.scope().exclude().clear();
            ctx.scope().exclude().addAll(scope.exclude());
        }
        applySettings(ctx, settings, session);
        if (organizer != null) ctx.organizer().restore(organizer);
        if (issues != null) ctx.restoreIssues(issues);
        if (tasks != null) ctx.restoreTasks(tasks);
        restoreToolStates(ctx, toolStates);
    }

    /**
     * Give every tool the state the file saved for it. One whose tool is not
     * registered, an extension that is not loaded yet or is not installed
     * here, is kept by the context until the tool registers rather than
     * dropped.
     */
    private static void restoreToolStates(SuiteContext ctx, java.util.Map<String, java.io.Serializable> toolStates) {
        if (toolStates == null) return;
        java.util.Map<String, ToolModule> byName = new java.util.HashMap<>();
        for (ToolModule t : ctx.tools()) byName.putIfAbsent(t.name(), t);
        for (java.util.Map.Entry<String, java.io.Serializable> saved : toolStates.entrySet()) {
            ToolModule t = byName.get(saved.getKey());
            if (t == null) {
                ctx.holdToolState(saved.getKey(), saved.getValue());
                continue;
            }
            // A tool puts its state back into its own components, so this is done
            // on the event thread. A project is read on a thread of its own, and a
            // tool filling a text box from there while the window laid itself out
            // could leave each waiting for the other, with the window frozen on
            // "Reading ...".
            Runnable put = () -> {
                try { t.restoreState(saved.getValue()); }
                catch (Exception ex) {
                    // Name the tool: a panel that comes up empty after a project
                    // opens is otherwise mystifying.
                    Debug.error("tool '" + t.name() + "' failed to restore its saved state", ex);
                }
            };
            if (SwingUtilities.isEventDispatchThread()) put.run();
            else {
                try { SwingUtilities.invokeAndWait(put); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); return; }
                catch (java.lang.reflect.InvocationTargetException ex) {
                    Debug.error("tool '" + t.name() + "' failed to restore its saved state", ex.getCause());
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    static int restoreV6(SuiteContext ctx, File file) throws Exception {
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(file)))) {
            ZipEntry e = zis.getNextEntry();
            if (e == null) throw new IOException("Input file is not in correct format");
            ObjectInputStream ois = ProjectObjectFilter.forArchive(zis);
            int version = ois.readInt();
            if (version > 6) {
                ctx.alert("suite", "This file was saved by a later version - restore may fail");
            }
            List<LogEntry> entries = (List<LogEntry>) ois.readObject();
            Scope scope = (Scope) ois.readObject();
            java.util.Map<String, String> settings = (java.util.Map<String, String>) ois.readObject();
            osertsuite.session.SessionManager.State session = null;
            if (version >= 2) {
                session = (osertsuite.session.SessionManager.State) ois.readObject();
            }
            java.util.List<osertsuite.organizer.OrganizerItem> organizer = null;
            if (version >= 3) {
                organizer = (java.util.List<osertsuite.organizer.OrganizerItem>) ois.readObject();
            }
            java.util.List<osertsuite.core.Issue> savedIssues = null;
            java.util.Map<String, java.io.Serializable> toolStates = null;
            if (version >= 4) {
                savedIssues = (java.util.List<osertsuite.core.Issue>) ois.readObject();
                toolStates = (java.util.Map<String, java.io.Serializable>) ois.readObject();
            }
            java.util.List<osertsuite.core.ScanTask.Snapshot> savedTasks = null;
            if (version >= 5) {
                savedTasks = (java.util.List<osertsuite.core.ScanTask.Snapshot>) ois.readObject();
            }

            ctx.setRestoring(true);
            try {
            ctx.store().replaceAll(entries == null ? new ArrayList<>() : entries);
            if (scope != null) {
                ctx.scope().include().clear();
                ctx.scope().include().addAll(scope.include());
                ctx.scope().exclude().clear();
                ctx.scope().exclude().addAll(scope.exclude());
            }
            applySettings(ctx, settings, session);
            if (organizer != null) ctx.organizer().restore(organizer);
            if (savedIssues != null) ctx.restoreIssues(savedIssues);
            if (savedTasks != null) ctx.restoreTasks(savedTasks);
            restoreToolStates(ctx, toolStates);
            int max = 0;
            List<LogEntry> all = ctx.store().all();
            for (LogEntry le : all) max = Math.max(max, le.number());
            LogEntry.setCounter(max);
            ctx.scopeChanged();
            // One bulk rebuild of the site map, not one tree sync per entry.
            ctx.siteMapReloaded(all);
            return all.size();
            } finally {
                ctx.setRestoring(false);
            }
        }
    }

    /**
     * Restore off the event thread, with a small progress dialog, so a large
     * project never freezes the window. The UI fans the restored data out in
     * bulk on the event thread. {@code onDone} runs on the event thread with
     * the number of history items restored.
     */
    public static void restoreAsync(SuiteContext ctx, java.awt.Component parent, File file,
                                    java.util.function.IntConsumer onDone) {
        inBackground(parent, "Opening project", file, () -> restore(ctx, file), onDone);
    }

    /** Do this with a project file off the event thread, with a window that says so meanwhile, and then {@code onDone} with what it counted. */
    private static void inBackground(java.awt.Component parent, String title, File file,
                                     java.util.concurrent.Callable<Integer> work, java.util.function.IntConsumer onDone) {
        java.awt.Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        if (owner == null && parent instanceof java.awt.Window w) owner = w;
        final JDialog progress = new JDialog(owner, title, java.awt.Dialog.ModalityType.MODELESS);
        JProgressBar bar = new JProgressBar();
        bar.setIndeterminate(true);
        JLabel label = Ui.label("Reading " + file.getName() + " (" + (file.length() / (1024 * 1024)) + " MB)...");
        JPanel body = new JPanel(new java.awt.BorderLayout(0, 8));
        body.setBorder(Ui.pad(16, 20, 16, 20));
        body.add(label, java.awt.BorderLayout.NORTH);
        body.add(bar, java.awt.BorderLayout.CENTER);
        progress.setContentPane(body);
        progress.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        progress.pack();
        progress.setSize(Math.max(380, progress.getWidth()), progress.getHeight());
        progress.setLocationRelativeTo(owner);
        progress.setVisible(true);

        Thread t = new Thread(() -> {
            int n = -1;
            Exception failure = null;
            // An Error (running out of memory, say) must still close the window.
            try { n = work.call(); }
            catch (Exception e) { failure = e; }
            catch (Throwable e) { failure = new Exception(e.toString(), e); }
            final int count = n;
            final Exception err = failure;
            SwingUtilities.invokeLater(() -> {
                progress.dispose();
                if (err != null) {
                    JOptionPane.showMessageDialog(parent, I18n.t("An error occurred: {0}", err.getMessage()),
                            I18n.t("Error"), JOptionPane.ERROR_MESSAGE);
                } else if (onDone != null) {
                    onDone.accept(count);
                }
            });
        }, "project-restore");
        t.setDaemon(true);
        t.start();
    }
}
