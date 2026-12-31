package osertsuite.intruder;

import osertsuite.ui.NoticeDialog;

import java.awt.Component;
import java.util.List;

/**
 * What is wrong with an attack's configuration, shown when Start attack is
 * pressed: the problems in a list, with the choice of going back to put them
 * right or starting regardless.
 */
final class AttackConfigDialog {
    private AttackConfigDialog() {}

    /**
     * Show the problems and wait for the choice.
     *
     * @return true to start the attack regardless, false to go back
     */
    static boolean ignore(Component owner, List<String> errors) {
        return NoticeDialog.ask(owner, NoticeDialog.Kind.ERROR, osertsuite.i18n.I18n.t("Intruder attack configuration"),
                osertsuite.i18n.I18n.t("There are issues with your attack configuration."), osertsuite.i18n.I18n.t("Errors"), errors, null, 1,
                osertsuite.i18n.I18n.t("Ignore"), osertsuite.i18n.I18n.t("Go back")).button() == 0;
    }
}
