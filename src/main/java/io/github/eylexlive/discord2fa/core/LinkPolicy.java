package io.github.eylexlive.discord2fa.core;

/**
 * A7: the two isolated decision points the owner may still change (coordinator note, 22 Nov late evening). Each is
 * ONE switch read through the methods below; nothing else in the code decides these questions. Not config keys (yet).
 *
 * <ul>
 *   <li><b>(a) A7.3 first bullet</b> {@link #requiredPlayersEnrolledByAdmin()}: true (A7 as specified) = a player with
 *       {@code discord2fa.required} who is not linked cannot self-link; the LINK_REQUIRED hold tells them to ask an
 *       administrator, whatever {@code authentication-for-players.enabled} says. false = the pre-A7 behaviour
 *       ("enrol yourself at the next login": with self-service on, the LINK_REQUIRED hold invites
 *       {@code /discord2fa enable}); every A7 self-link announcement still applies.</li>
 *   <li><b>(b) {@code [This isn't me]}</b> {@link #notMeButton()}: whether the DM of an administrator's link carries the
 *       button (the DM text itself is built in one place, {@code AuthService#adminLinkNotice}).</li>
 * </ul>
 */
public final class LinkPolicy {

    /** How long a {@code [This isn't me]} button works after the link was made (7 days). */
    public static final long NOT_ME_VALIDITY_MILLIS = 7L * 24L * 60L * 60L * 1000L;

    private static volatile boolean requiredByAdmin = true;
    private static volatile boolean notMeButton = true;

    private LinkPolicy() {
    }

    /** @return decision point (a): required players are enrolled by an administrator only */
    public static boolean requiredPlayersEnrolledByAdmin() {
        return requiredByAdmin;
    }

    /**
     * @param selfService {@code authentication-for-players.enabled}
     * @return true if a player with {@code discord2fa.required} may link themselves (the LINK_REQUIRED hold offers it)
     */
    public static boolean requiredMaySelfLink(boolean selfService) {
        return selfService && !requiredByAdmin;
    }

    /** @return decision point (b): the admin-link DM carries {@code [This isn't me]} */
    public static boolean notMeButton() {
        return notMeButton;
    }

    /** Tests only: flips the switches (restore them afterwards). */
    public static void setForTests(boolean requiredPlayersEnrolledByAdmin, boolean withNotMeButton) {
        requiredByAdmin = requiredPlayersEnrolledByAdmin;
        notMeButton = withNotMeButton;
    }
}
