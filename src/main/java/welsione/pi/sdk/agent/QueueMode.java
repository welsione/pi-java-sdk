package welsione.pi.sdk.agent;

/** How queued steering/follow-up messages are drained (pi's {@code QueueMode}). */
public enum QueueMode {
    /** Drain and inject every queued message at the drain point. */
    ALL,
    /** Drain and inject only the oldest queued message, leaving the rest for later drain points. */
    ONE_AT_A_TIME
}