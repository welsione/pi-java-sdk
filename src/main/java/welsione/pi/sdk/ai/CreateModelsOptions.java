package welsione.pi.sdk.ai;

/** Options for {@link ModelCollections#createModels} (pi-ai's {@code CreateModelsOptions}). */
public final class CreateModelsOptions {
    public InMemoryCredentialStore credentials;
    public InMemoryModelsStore modelsStore;
    public ProviderAuthContext authContext;
    public ClientIdentity.Identity identity;

    public CreateModelsOptions credentials(InMemoryCredentialStore value) { credentials = value; return this; }
    public CreateModelsOptions modelsStore(InMemoryModelsStore value) { modelsStore = value; return this; }
    public CreateModelsOptions authContext(ProviderAuthContext value) { authContext = value; return this; }
    public CreateModelsOptions identity(ClientIdentity.Identity value) { identity = value; return this; }
}
