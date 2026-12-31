package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * One damaged record in the middle of a project file must not cost every
 * record written after it: opening the project scans the log, and a bad
 * checksum part-way through is not a torn tail.
 */
public final class ProjectStoreMidCorruptionTest {

    public void run() {
        Harness.suite("project store: a corrupt record mid-file");

        Harness.test("records after one corrupt index record survive opening the project", () -> {
            try {
                Path p = Files.createTempFile("midcorrupt-", ".store");
                p.toFile().deleteOnExit();
                Files.delete(p);
                ProjectStore s = new ProjectStore(p, 1024 * 1024);
                long first = s.append(ProjectStore.ENTRY, Bytes.bytes("entry-1"));
                s.append(ProjectStore.ENTRY, Bytes.bytes("entry-2"));
                s.append(ProjectStore.ENTRY, Bytes.bytes("entry-3"));
                s.append(ProjectStore.SNAPSHOT, Bytes.bytes("snapshot"));
                s.close();
                long sizeBefore = Files.size(p);

                // One flipped bit inside the first record's data (bit rot, or a
                // reordered write lost in a power cut): its frame is intact.
                try (RandomAccessFile raf = new RandomAccessFile(p.toFile(), "rw")) {
                    long at = first + ProjectStore.FRAME + 2;
                    raf.seek(at);
                    int v = raf.read();
                    raf.seek(at);
                    raf.write(v ^ 0x01);
                }

                List<String> seen = new ArrayList<>();
                ProjectStore r = new ProjectStore(p, 1024 * 1024);
                r.scan((type, offset, data) -> seen.add(Bytes.str(data)));
                r.close();

                Expect.isTrue(seen.contains("entry-3"), "a later entry is still read; saw " + seen);
                Expect.isTrue(seen.contains("snapshot"), "the session snapshot after it is still read; saw " + seen);
                Expect.equal(Files.size(p), sizeBefore, "the file on disk is not cut short at the damaged record");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a flipped bit in a record's length field loses only that record, and appends land after the rest", () -> {
            try {
                Path p = Files.createTempFile("midcorrupt-", ".store");
                p.toFile().deleteOnExit();
                Files.delete(p);
                ProjectStore s = new ProjectStore(p, 1024 * 1024);
                long first = s.append(ProjectStore.ENTRY, Bytes.bytes("entry-1"));
                s.append(ProjectStore.ENTRY, Bytes.bytes("entry-2"));
                s.append(ProjectStore.ENTRY, Bytes.bytes("entry-3"));
                s.close();
                long sizeBefore = Files.size(p);
                try (RandomAccessFile raf = new RandomAccessFile(p.toFile(), "rw")) {
                    raf.seek(first + 3);   // low byte of the length
                    int v = raf.read();
                    raf.seek(first + 3);
                    raf.write(v ^ 0x02);
                }
                List<String> seen = new ArrayList<>();
                ProjectStore r = new ProjectStore(p, 1024 * 1024);
                r.scan((type, offset, data) -> seen.add(Bytes.str(data)), false);
                Expect.equal(Files.size(p), sizeBefore, "a read-only scan does not change the file");
                r.close();
                Expect.equal(seen.toString(), "[entry-2, entry-3]", "the records after the damaged one are found");

                seen.clear();
                r = new ProjectStore(p, 1024 * 1024);
                r.scan((type, offset, data) -> seen.add(Bytes.str(data)));
                r.append(ProjectStore.ENTRY, Bytes.bytes("entry-4"));
                r.close();
                Expect.equal(Files.size(p), sizeBefore + ProjectStore.FRAME + 1 + 7, "nothing was cut and the append went to the end");
                seen.clear();
                r = new ProjectStore(p, 1024 * 1024);
                r.scan((type, offset, data) -> seen.add(Bytes.str(data)));
                r.close();
                Expect.equal(seen.toString(), "[entry-2, entry-3, entry-4]", "the appended record is read back");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("resync over a large payload whose header is damaged finishes promptly and finds the tail", () -> {
            try {
                Path p = Files.createTempFile("midcorrupt-", ".store");
                p.toFile().deleteOnExit();
                Files.delete(p);
                ProjectStore s = new ProjectStore(p, 1024 * 1024);
                s.append(ProjectStore.ENTRY, Bytes.bytes("entry-1"));
                byte[] body = new byte[32 << 20];
                new java.util.Random(42).nextBytes(body);
                long bodyOff = s.append(ProjectStore.BODY, body);
                s.append(ProjectStore.ENTRY, Bytes.bytes("tail"));
                s.close();
                // Destroy the body record's claimed length: resync must now
                // scan the whole 16 MB payload byte by byte for the tail.
                try (RandomAccessFile raf = new RandomAccessFile(p.toFile(), "rw")) {
                    raf.seek(bodyOff);
                    raf.writeInt(Integer.MAX_VALUE);
                }
                List<String> seen = new ArrayList<>();
                boolean[] finished = new boolean[1];
                long[] allocated = new long[1];
                var mx = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
                Thread t = new Thread(() -> {
                    long before = mx.getThreadAllocatedBytes(Thread.currentThread().getId());
                    try {
                        ProjectStore r = new ProjectStore(p, 1024 * 1024);
                        r.scan((type, offset, data) -> seen.add(data == null ? "<body>" : Bytes.str(data)), false);
                        r.close();
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                    allocated[0] = mx.getThreadAllocatedBytes(Thread.currentThread().getId()) - before;
                    finished[0] = true;
                });
                t.setDaemon(true);
                t.start();
                t.join(10000);
                Expect.isTrue(finished[0], "the scan finished within 10 s instead of CRC-checking every candidate offset");
                Expect.isTrue(allocated[0] < (256L << 20),
                        "resync allocated " + (allocated[0] >> 20) + " MB hunting through a 32 MB payload");
                Expect.isTrue(seen.contains("tail"), "the record after the damaged body is still found; saw " + seen);
                Expect.isTrue(seen.contains("entry-1"), "the record before it is still read");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
