package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;

/**
 * A response body is stored as the website sent it, so a website can put bytes in it
 * that look like a whole record of the project file. When a crash cuts the file inside
 * such a body, opening the project must end at the cut record, as a torn tail always
 * has: searching on through the body would read the website's record as the project's.
 */
public final class ProjectStoreTornBodyTest {

    /** A record as the store frames one: length, checksum, type, data. */
    private static byte[] frame(byte type, byte[] data) {
        ByteBuffer b = ByteBuffer.allocate(ProjectStore.FRAME + 1 + data.length);
        b.position(ProjectStore.FRAME);
        b.put(type).put(data);
        CRC32 c = new CRC32();
        c.update(b.array(), ProjectStore.FRAME, 1 + data.length);
        b.putInt(0, 1 + data.length).putInt(4, (int) c.getValue());
        return b.array();
    }

    public void run() {
        Harness.suite("project store: a torn body holding a forged record");

        Harness.test("a crash inside a body does not read a record the website put in it", () -> {
            try {
                Path p = Files.createTempFile("tornbody-", ".store");
                p.toFile().deleteOnExit();
                Files.delete(p);
                byte[] noise = new byte[1500], more = new byte[1500];
                new java.util.Random(7).nextBytes(noise);   // will not compress, so it is kept as sent
                new java.util.Random(8).nextBytes(more);
                byte[] forged = frame(ProjectStore.SNAPSHOT, Bytes.bytes("forged by the website"));
                byte[] body = new byte[noise.length + forged.length + more.length];
                System.arraycopy(noise, 0, body, 0, noise.length);
                System.arraycopy(forged, 0, body, noise.length, forged.length);
                System.arraycopy(more, 0, body, noise.length + forged.length, more.length);

                ProjectStore s = new ProjectStore(p, 1024 * 1024);
                s.append(ProjectStore.ENTRY, Bytes.bytes("entry-1"));
                long at = s.append(ProjectStore.BODY, body);
                s.close();
                // The crash: the body's record is cut after the forged record, before its own end.
                long cut = at + ProjectStore.FRAME + 1 + noise.length + forged.length + 100;
                try (RandomAccessFile raf = new RandomAccessFile(p.toFile(), "rw")) { raf.setLength(cut); }

                List<String> seen = new ArrayList<>();
                ProjectStore r = new ProjectStore(p, 1024 * 1024);
                r.scan((type, offset, data) -> seen.add(type + ":" + (data == null ? "" : Bytes.str(data))));
                r.close();
                Expect.isFalse(seen.toString().contains("forged"), "the website's record is not read; saw " + seen);
                Expect.isTrue(seen.contains(ProjectStore.ENTRY + ":entry-1"), "the record before the cut is kept; saw " + seen);
                Expect.equal(Files.size(p), at, "the torn record is cut off");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
