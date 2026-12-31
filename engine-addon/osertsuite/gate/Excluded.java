package osertsuite.gate;

import org.parosproxy.paros.core.scanner.NameValuePair;
import org.parosproxy.paros.core.scanner.ScannerParam;
import org.parosproxy.paros.core.scanner.ScannerParamFilter;
import org.parosproxy.paros.model.Model;
import org.parosproxy.paros.network.HttpMessage;

/**
 * The parameters the audit is told to leave alone. The engine applies that list to the points of its own ways; a way of this add-on
 * that names its points otherwise, or moves a parameter, asks it here.
 */
final class Excluded {

    private Excluded() {}

    /**
     * Whether the audit is to leave this parameter alone. A list that cannot be read leaves every parameter out: the user's word that
     * one is to be left alone is not to be lost to a fault.
     */
    static boolean of(HttpMessage message, NameValuePair parameter) {
        try {
            ScannerParam options = Model.getSingleton().getOptionsParam().getParamSet(ScannerParam.class);
            for (ScannerParamFilter f : options.getExcludedParamList()) if (f.isToExclude(message, parameter)) return true;
            return false;
        } catch (RuntimeException e) {
            return true;
        }
    }
}
