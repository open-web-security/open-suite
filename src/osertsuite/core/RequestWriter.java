package osertsuite.core;

import java.io.IOException;
import java.io.OutputStream;

/** How the bytes of an HTTP/1 request go onto the connection. The default writes them all at once. */
@FunctionalInterface
public interface RequestWriter {
    void write(OutputStream out, byte[] request) throws IOException;
}
