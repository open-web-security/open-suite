import opensuite.core.LogEntry;
import opensuite.core.SuiteContext;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A situation to measure: what the origin serves, what the browser does with it, which number is compared, and any
 * condition put on the proxy while it runs. A new scenario is one more entry in {@link #all()}; nothing else changes.
 */
interface Scenario {
    String name();

    String about();

    Site site();

    /** The metric the comparison is about; every metric the script returns is reported as well. */
    default String primary() { return "load"; }

    /** The metrics each comparison is run on (an interval and a test for each); the primary one unless a scenario says more than one matters. */
    default java.util.List<String> compared() { return java.util.List.of(primary()); }

    /** Whether each sample starts with the proxy's kept server connections closed. A scenario about reuse between pages says false. */
    default boolean coldPool() { return true; }

    /** A page-side measurement: an async JavaScript expression that resolves to a JSON object of numbers, in milliseconds or counts. */
    default String script() { return PAGE_LOAD; }

    /** The proxy's own condition for the length of the scenario (a slow listener, say); closing the result removes it. */
    default AutoCloseable condition(SuiteContext ctx) { return () -> { }; }

    /** The page's own Navigation Timing and Resource Timing: when it loaded, when the document began, how its resources fared and how many connections it opened. */
    String PAGE_LOAD = "(async()=>{for(let i=0;i<50&&!(performance.getEntriesByType('navigation')[0]||{}).loadEventEnd;i++)await new Promise(r=>setTimeout(r,20));"
            + "const n=performance.getEntriesByType('navigation')[0],r=performance.getEntriesByType('resource');"
            + "const d=r.map(e=>e.responseEnd-e.startTime).sort((a,b)=>a-b);"
            + "return JSON.stringify({ttfb:n.responseStart,dcl:n.domContentLoadedEventEnd,load:n.loadEventEnd,resources:r.length,"
            + "resource_p50:d[Math.floor(d.length*0.5)]||0,resource_p95:d[Math.floor(d.length*0.95)]||0,"
            + "browser_connections:r.filter(e=>e.connectEnd>e.connectStart).length+(n.connectEnd>n.connectStart?1:0)});})()";

    /** Every scenario there is, by name, in the order they are run by default. */
    static Map<String, Scenario> all() {
        Map<String, Scenario> m = new LinkedHashMap<>();
        for (Scenario s : new Scenario[]{page(), warm(), listener(), download(), posts()}) m.put(s.name(), s);
        return m;
    }

    static Scenario page() {
        return new Scenario() {
            public String name() { return "page"; }
            public String about() { return "60 resources (1.2 MB) over HTTPS, 10 ms think time, every sample cold"; }
            public Site site() { return Site.page(60, 10); }
        };
    }

    static Scenario warm() {
        return new Scenario() {
            public String name() { return "warm"; }
            public String about() { return "the page again, the proxy keeping its server connections from one sample to the next, as for a user's second page"; }
            public Site site() { return Site.page(60, 10); }
            public boolean coldPool() { return false; }
        };
    }

    static Scenario listener() {
        return new Scenario() {
            public String name() { return "listener"; }
            public String about() { return "the page with a site-map listener that takes 5 ms for every exchange, standing for an extension or a heavy consumer of the history"; }
            public Site site() { return Site.page(60, 10); }
            public AutoCloseable condition(SuiteContext ctx) {
                SuiteContext.SiteMapListener slow = new SuiteContext.SiteMapListener() {
                    @Override public void siteMapChanged(LogEntry e) { try { Thread.sleep(5); } catch (InterruptedException x) { Thread.currentThread().interrupt(); } }
                };
                ctx.addSiteMapListener(slow);
                return () -> ctx.removeSiteMapListener(slow);
            }
        };
    }

    static Scenario download() {
        return new Scenario() {
            public String name() { return "download"; }
            public String about() { return "one 16 MB download: when its first byte and its last reach the page"; }
            public Site site() { return new Site().html("/", "<!doctype html><title>bench</title>", 0).add("/big", Site.filler(1, 16 << 20, ""), "application/octet-stream", 0); }
            public String primary() { return "done"; }
            public java.util.List<String> compared() { return java.util.List.of("first_byte", "done"); }
            public String script() {
                return "(async()=>{const t=performance.now();const r=await fetch('/big');const rd=r.body.getReader();let first=0,n=0;"
                        + "for(;;){const c=await rd.read();if(c.done)break;if(!first)first=performance.now()-t;n+=c.value.length;}"
                        + "return JSON.stringify({first_byte:first,done:performance.now()-t,bytes:n});})()";
            }
        };
    }

    static Scenario posts() {
        return new Scenario() {
            public String name() { return "posts"; }
            public String about() { return "30 JSON POSTs sent at once from the page: requests that must never be repeated"; }
            public Site site() { Site s = new Site().html("/", "<!doctype html><title>bench</title>", 0); s.acceptsPosts = true; return s; }
            public String primary() { return "done"; }
            public String script() {
                return "(async()=>{const t=performance.now();const rs=await Promise.all(Array.from({length:30},(_,i)=>fetch('/post/'+i,{method:'POST',"
                        + "headers:{'content-type':'application/json'},body:JSON.stringify({i:i,pad:'x'.repeat(512)})})));"
                        + "return JSON.stringify({done:performance.now()-t,ok:rs.filter(r=>r.ok).length});})()";
            }
        };
    }
}
