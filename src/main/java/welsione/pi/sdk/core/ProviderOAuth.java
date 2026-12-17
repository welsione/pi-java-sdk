package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.Credentials;
import welsione.pi.sdk.util.CancellationToken;

import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

/** Extension-registered custom provider OAuth configuration (pi's {@code ProviderConfig.oauth}). */
public final class ProviderOAuth {
    public String name;
    public boolean isSubscription;
    public boolean usesCallbackServer;
    public Login login;
    public BiFunction<Credentials.StoredCredential, CancellationToken, Credentials.StoredCredential> refreshToken;
    public Function<Credentials.StoredCredential, String> getApiKey;

    public static final class LoginCallbacks {
        public Consumer<String> onAuthUrl;
        public Consumer<String> onDeviceCode;
        public Function<String, String> prompt;
        public CancellationToken signal;
    }

    @FunctionalInterface
    public interface Login {
        Credentials.StoredCredential login(LoginCallbacks callbacks) throws Exception;
    }

    public ProviderOAuth name(String value) { name = value; return this; }
    public ProviderOAuth isSubscription(boolean value) { isSubscription = value; return this; }
    public ProviderOAuth usesCallbackServer(boolean value) { usesCallbackServer = value; return this; }
    public ProviderOAuth login(Login value) { login = value; return this; }
    public ProviderOAuth refreshToken(BiFunction<Credentials.StoredCredential, CancellationToken,
            Credentials.StoredCredential> value) { refreshToken = value; return this; }
    public ProviderOAuth getApiKey(Function<Credentials.StoredCredential, String> value) { getApiKey = value; return this; }

    /** Wrap a lazily loaded OAuth config (pi's {@code lazyOAuth}). */
    public static ProviderOAuth lazy(java.util.function.Supplier<ProviderOAuth> load) {
        return lazy(null, false, load);
    }

    public static ProviderOAuth lazy(String name, boolean isSubscription, java.util.function.Supplier<ProviderOAuth> load) {
        ProviderOAuth lazy = new ProviderOAuth();
        lazy.name = name;
        lazy.isSubscription = isSubscription;
        final ProviderOAuth[] cache = new ProviderOAuth[1];
        java.util.function.Supplier<ProviderOAuth> cached = () -> {
            if (cache[0] == null) cache[0] = load.get();
            return cache[0];
        };
        lazy.login = callbacks -> cached.get().login.login(callbacks);
        lazy.refreshToken = (credential, signal) -> {
            ProviderOAuth loaded = cached.get();
            if (loaded.refreshToken == null) throw new UnsupportedOperationException("OAuth refresh not supported");
            return loaded.refreshToken.apply(credential, signal);
        };
        lazy.getApiKey = credential -> {
            ProviderOAuth loaded = cached.get();
            return loaded.getApiKey != null ? loaded.getApiKey.apply(credential) : credential.access();
        };
        return lazy;
    }
}
