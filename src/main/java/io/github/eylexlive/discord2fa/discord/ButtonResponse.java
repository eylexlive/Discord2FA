package io.github.eylexlive.discord2fa.discord;

import java.util.Objects;

/**
 * What the gateway must do after a button click, as decided by {@link GatewayListener#onButton}.
 * No Bukkit or JDA imports.
 *
 * <ul>
 *   <li>{@link #accepted(String)}: edit the DM to {@code messageText} and remove all buttons
 *       (spec 5.3.6 "edit the Discord message to Approved and remove the buttons").</li>
 *   <li>{@link #rejected(String)}: leave the DM unchanged and send {@code ephemeralText} as an ephemeral
 *       follow-up (spec 5.3.7 "This request is no longer valid").</li>
 * </ul>
 *
 * @param accepted      true to edit the message, false to answer ephemerally
 * @param messageText   new DM content when accepted, else null
 * @param ephemeralText ephemeral reply when rejected, else null
 */
public final class ButtonResponse {
    private final boolean accepted;
    private final String messageText;
    private final String ephemeralText;

    public ButtonResponse(boolean accepted, String messageText, String ephemeralText) {
        if (accepted) {
            Objects.requireNonNull(messageText, "messageText");
        } else {
            Objects.requireNonNull(ephemeralText, "ephemeralText");
        }

        this.accepted = accepted;
        this.messageText = messageText;
        this.ephemeralText = ephemeralText;
    }

    public boolean accepted() {
        return accepted;
    }

    public String messageText() {
        return messageText;
    }

    public String ephemeralText() {
        return ephemeralText;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof ButtonResponse)) {
            return false;
        }
        ButtonResponse that = (ButtonResponse) o;
        return accepted == that.accepted
                && Objects.equals(messageText, that.messageText)
                && Objects.equals(ephemeralText, that.ephemeralText);
    }

    @Override
    public int hashCode() {
        return Objects.hash(accepted, messageText, ephemeralText);
    }

    @Override
    public String toString() {
        return "ButtonResponse[accepted=" + accepted + ", messageText=" + messageText + ", ephemeralText=" + ephemeralText + "]";
    }

    /**
     * @param newMessageText final text of the DM (rendered, plain Discord markdown)
     * @return an accepted response
     */
    public static ButtonResponse accepted(String newMessageText) {
        return new ButtonResponse(true, newMessageText, null);
    }

    /**
     * @param ephemeralText text for the clicking user only
     * @return a rejected response
     */
    public static ButtonResponse rejected(String ephemeralText) {
        return new ButtonResponse(false, null, ephemeralText);
    }
}
