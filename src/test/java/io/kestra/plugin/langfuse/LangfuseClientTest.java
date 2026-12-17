package io.kestra.plugin.langfuse;

import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LangfuseClientTest {
    @Test
    void normalizeHost() {
        assertThat(LangfuseClient.normalizeHost("https://cloud.langfuse.com/"), is("https://cloud.langfuse.com"));
        assertThat(LangfuseClient.normalizeHost("https://lf.acme.io/api/public"), is("https://lf.acme.io"));
        assertThat(LangfuseClient.normalizeHost(" https://lf.acme.io/api/public/ "), is("https://lf.acme.io"));
    }

    @Test
    void rejectsHostWithoutScheme() {
        assertThrows(IllegalArgumentException.class, () -> LangfuseClient.normalizeHost("cloud.langfuse.com"));
    }
}
