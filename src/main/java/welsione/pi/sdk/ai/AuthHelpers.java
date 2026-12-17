package welsione.pi.sdk.ai;

import welsione.pi.sdk.core.ProviderOAuth;

import java.util.List;

/** Auth helper constructors (pi-ai's {@code auth/helpers.js}). */
public final class AuthHelpers {
    private AuthHelpers() {
    }

    public static ApiKeyAuth envApiKeyAuth(String name, List<String> envVars) {
        return new ApiKeyAuth(name, envVars);
    }

    public static ProviderOAuth lazyOAuth(java.util.function.Supplier<ProviderOAuth> load) {
        return ProviderOAuth.lazy(load);
    }

    public static ProviderAuthContext defaultProviderAuthContext() {
        return ProviderAuthContext.defaultContext();
    }
}
