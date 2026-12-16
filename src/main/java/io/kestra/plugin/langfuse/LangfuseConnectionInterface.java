package io.kestra.plugin.langfuse;

import io.kestra.core.models.property.Property;

public interface LangfuseConnectionInterface {
    String DEFAULT_HOST = "https://cloud.langfuse.com";

    String HOST_TITLE = "Langfuse host";
    String HOST_DESCRIPTION = """
        Base URL of your Langfuse instance, without the `/api/public` suffix (it is appended automatically). \
        Use `https://cloud.langfuse.com` for the EU cloud (default), `https://us.cloud.langfuse.com` for the US cloud, \
        or the URL of your self-hosted instance, which may be on a private network: the host is not restricted to public addresses.""";

    String PUBLIC_KEY_TITLE = "Langfuse public key";
    String PUBLIC_KEY_DESCRIPTION = "Public key of the project API key pair (starts with `pk-lf-`). Used as the HTTP Basic username.";

    String SECRET_KEY_TITLE = "Langfuse secret key";
    String SECRET_KEY_DESCRIPTION = "Secret key of the project API key pair (starts with `sk-lf-`). Used as the HTTP Basic password. Store it with `{{ secret('LANGFUSE_SECRET_KEY') }}`.";

    Property<String> getHost();

    Property<String> getPublicKey();

    Property<String> getSecretKey();
}
