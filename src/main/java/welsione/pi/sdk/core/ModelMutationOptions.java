package welsione.pi.sdk.core;

/** Options for model/thinking mutations (pi's {@code ModelMutationOptions}). */
public final class ModelMutationOptions {
    /** Persist the new value to global defaults. */
    public boolean persist;

    public ModelMutationOptions persist(boolean value) {
        persist = value;
        return this;
    }
}
