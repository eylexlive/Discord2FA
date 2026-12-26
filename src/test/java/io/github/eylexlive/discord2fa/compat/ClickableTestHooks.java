package io.github.eylexlive.discord2fa.compat;

/** Test access to {@link Clickable}'s probes from other packages. */
public final class ClickableTestHooks {

    private ClickableTestHooks() {
    }

    /**
     * @param available whether the chat component API counts as present (null = probe again)
     */
    public static void components(Boolean available) {
        Clickable.setEnvForTests(null, available);
    }
}
