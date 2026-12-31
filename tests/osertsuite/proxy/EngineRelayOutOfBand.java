package osertsuite.proxy;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;

import java.nio.charset.StandardCharsets;

/** For the tests of another package: the relay's judgement of what goes to the engine's out-of-band server. */
public final class EngineRelayOutOfBand {
    private EngineRelayOutOfBand() {}

    public static void server(HttpService svc) { EngineRelay.outOfBandServer(svc); }

    public static boolean is(HttpService svc, String requestLine) {
        return EngineRelay.toOutOfBand(svc, new HttpMessage((requestLine + "\r\nHost: x\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1)));
    }
}
