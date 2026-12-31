package broken;

import osertsuite.core.SuiteContext;
import osertsuite.core.ToolModule;

/**
 * An extension whose load stops half way: it declares a sink, which the loader
 * registers, and then cannot build its tabs. A load that fails leaves nothing
 * of the extension on the suite, so the sink must go too.
 */
public class BrokenTabsExtension implements ToolModule {

    @Override public String name() { return "broken-tabs"; }

    @Override public SuiteContext.MessageSink sink() { return (svc, req, resp, caption) -> { }; }

    @Override public Tab[] tabs() { throw new IllegalStateException("no tabs today"); }
}
