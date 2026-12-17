package welsione.pi.sdk.core;

/** Options for sendCustomMessage / sendUserMessage. */
public final class SendMessageOptions {
    public Boolean triggerTurn;
    public String deliverAs; // "steer" | "followUp" | "nextTurn"
    public Boolean expandPromptTemplates;

    public SendMessageOptions triggerTurn(boolean value) { triggerTurn = value; return this; }
    public SendMessageOptions deliverAs(String value) { deliverAs = value; return this; }
    public SendMessageOptions expandPromptTemplates(boolean value) { expandPromptTemplates = value; return this; }
}
