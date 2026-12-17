package io.kestra.plugin.langfuse;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.kestra.core.http.HttpRequest;
import io.kestra.core.http.client.HttpClient;
import io.kestra.core.http.client.HttpClientResponseException;
import io.kestra.core.http.client.configurations.HttpConfiguration;
import io.kestra.core.http.client.configurations.TimeoutConfiguration;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;

import java.io.Closeable;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** One instance per task run or trigger poll. */
public final class LangfuseClient implements Closeable {
    private static final ObjectMapper MAPPER = JacksonMapper.ofJson();
    private static final String API_SUFFIX = "/api/public";
    private static final int ERROR_MESSAGE_MAX_LENGTH = 200;
    private static final Pattern CREDENTIAL_PATTERN = Pattern.compile("(?i)((sk|pk)-lf-[A-Za-z0-9-]+|(basic|bearer)\\s+[A-Za-z0-9+/=._-]+)");

    private final RunContext runContext;
    private final HttpClient httpClient;
    private final String apiUrl;
    private final String authorization;
    private final String host;
    private final String publicKey;
    private final String secretKey;

    private LangfuseClient(RunContext runContext, HttpClient httpClient, String host, String publicKey, String secretKey) {
        this.runContext = runContext;
        this.httpClient = httpClient;
        this.host = host;
        this.publicKey = publicKey;
        this.secretKey = secretKey;
        this.apiUrl = host + API_SUFFIX;
        this.authorization = "Basic " + Base64.getEncoder().encodeToString((publicKey + ":" + secretKey).getBytes(StandardCharsets.UTF_8));
    }

    public static LangfuseClient create(RunContext runContext, LangfuseConnectionInterface connection) throws Exception {
        var rHost = normalizeHost(runContext.render(connection.getHost()).as(String.class).orElse(LangfuseConnectionInterface.DEFAULT_HOST));
        var rPublicKey = runContext.render(connection.getPublicKey()).as(String.class)
            .orElseThrow(() -> new IllegalArgumentException("publicKey is required to authenticate with Langfuse."));
        var rSecretKey = runContext.render(connection.getSecretKey()).as(String.class)
            .orElseThrow(() -> new IllegalArgumentException("secretKey is required to authenticate with Langfuse."));

        var httpClient = HttpClient.builder()
            .runContext(runContext)
            .configuration(HttpConfiguration.builder()
                .timeout(TimeoutConfiguration.builder()
                    .connectTimeout(Property.ofValue(Duration.ofSeconds(10)))
                    .readIdleTimeout(Property.ofValue(Duration.ofSeconds(60)))
                    .build())
                .build())
            .build();
        return new LangfuseClient(runContext, httpClient, rHost, rPublicKey, rSecretKey);
    }

    static String normalizeHost(String host) {
        var normalized = host.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.endsWith(API_SUFFIX)) {
            normalized = normalized.substring(0, normalized.length() - API_SUFFIX.length());
        }
        if (!normalized.startsWith("http://") && !normalized.startsWith("https://")) {
            throw new IllegalArgumentException("Invalid Langfuse host '" + host + "': it must start with http:// or https://, for example https://cloud.langfuse.com.");
        }
        return normalized;
    }

    /** `resource` names what is being read or written, so a 404 tells the user which object was not found. */
    public JsonNode get(String path, Map<String, Object> query, String resource) {
        return call("GET", path, query, null, resource);
    }

    public JsonNode post(String path, Object body, String resource) {
        return call("POST", path, null, body, resource);
    }

    public JsonNode patch(String path, Object body, String resource) {
        return call("PATCH", path, null, body, resource);
    }

    /**
     * Walks a cursor-paginated endpoint returning `{data: [...], meta: {cursor}}`, passing each item to
     * {@code consumer} until the cursor is absent, {@code maxResults} is reached or {@code consumer} returns false.
     * Returns the number of items seen.
     */
    public long walk(String path, Map<String, Object> query, int pageSize, long maxResults, String resource, Predicate<Map<String, Object>> consumer) {
        var seen = 0L;
        String cursor = null;
        while (seen < maxResults) {
            var params = new LinkedHashMap<>(query);
            params.put("limit", pageSize);
            params.put("cursor", cursor);
            var body = get(path, params, resource);
            for (var item : body.path("data")) {
                if (seen >= maxResults) {
                    return seen;
                }
                seen++;
                if (!consumer.test(MAPPER.convertValue(item, new TypeReference<Map<String, Object>>() {}))) {
                    return seen;
                }
            }
            var next = body.path("meta").path("cursor").asText(null);
            // A page can be empty while a cursor is present; only an absent or repeated cursor ends the walk.
            if (next == null || next.isBlank() || next.equals(cursor)) {
                break;
            }
            cursor = next;
        }
        return seen;
    }

    private JsonNode call(String method, String path, Map<String, Object> query, Object body, String resource) {
        var builder = HttpRequest.builder()
            .method(method)
            .uri(buildUri(path, query))
            .addHeader("Authorization", authorization)
            .addHeader("Accept", "application/json");
        if (body != null) {
            builder
                .addHeader("Content-Type", "application/json")
                .body(HttpRequest.JsonRequestBody.builder().content(body).build());
        }

        try {
            var response = httpClient.request(builder.build(), String.class);
            var raw = response.getBody();
            if (raw == null || raw.isBlank()) {
                throw new LangfuseApiException("Langfuse returned an empty response for " + method + " " + path + ". Check that 'host' points to a Langfuse instance.", response.getStatus().getCode());
            }
            return MAPPER.readTree(raw);
        } catch (HttpClientResponseException e) {
            throw mapError(e, resource);
        } catch (LangfuseApiException e) {
            throw e;
        } catch (Exception e) {
            throw new LangfuseApiException("Failed to call Langfuse " + method + " " + path + ": " + e.getMessage(), e);
        }
    }

    private LangfuseApiException mapError(HttpClientResponseException e, String resource) {
        var status = e.getResponse().getStatus().getCode();
        var detail = errorBody(e);
        var message = switch (status) {
            case 401 -> "Langfuse rejected the credentials (HTTP 401). Check that publicKey and secretKey are a matching pair for the same project, and that host '" + host
                + "' matches the project region (EU https://cloud.langfuse.com, US https://us.cloud.langfuse.com, or your self-hosted URL).";
            case 403 -> "Langfuse denied access to " + resource + " (HTTP 403). Check that the API key pair belongs to a project allowed to use this feature." + suffix(detail);
            case 404 -> "Langfuse could not find " + resource + " (HTTP 404). Check the name, label, version or id, and that the keys belong to the right project." + suffix(detail);
            case 429 -> {
                var retryAfter = e.getResponse().getHeaders().firstValue("Retry-After").orElse("unknown");
                yield "Langfuse rate limit exceeded (HTTP 429), Retry-After: " + retryAfter + "s. Reduce the call frequency or configure a retry on the task.";
            }
            default -> status >= 500
                ? "Langfuse server error (HTTP " + status + ") while accessing " + resource + ". Retry later or check the Langfuse status page. " + detail
                : "Langfuse returned HTTP " + status + " while accessing " + resource + ". " + detail;
        };
        return new LangfuseApiException(message, status);
    }

    private static String suffix(String detail) {
        return detail.isBlank() ? "" : " Langfuse said: " + detail;
    }

    /** Keeps only the Langfuse `message`, truncated and stripped of anything that looks like a credential. */
    private String errorBody(HttpClientResponseException e) {
        var body = e.getResponse().getBody();
        var text = switch (body) {
            case null -> "";
            case byte[] bytes -> new String(bytes, StandardCharsets.UTF_8);
            default -> String.valueOf(body);
        };
        String message;
        try {
            var json = MAPPER.readTree(text);
            message = json.path("message").asText(json.path("error").asText(""));
        } catch (Exception ignored) {
            return "";
        }
        message = CREDENTIAL_PATTERN.matcher(message).replaceAll("[redacted]");
        for (var secret : new String[] {publicKey, secretKey}) {
            if (secret != null && !secret.isBlank()) {
                message = message.replace(secret, "[redacted]");
            }
        }
        return message.length() > ERROR_MESSAGE_MAX_LENGTH ? message.substring(0, ERROR_MESSAGE_MAX_LENGTH) + "..." : message;
    }

    private URI buildUri(String path, Map<String, Object> query) {
        var builder = new StringBuilder(apiUrl).append(path);
        var separator = '?';
        if (query != null) {
            for (var entry : query.entrySet()) {
                var value = entry.getValue();
                if (value == null) {
                    continue;
                }
                var values = value instanceof Iterable<?> iterable ? iterable : List.of(value);
                for (var item : values) {
                    builder.append(separator).append(encode(entry.getKey())).append('=').append(encode(String.valueOf(item)));
                    separator = '&';
                }
            }
        }
        return URI.create(builder.toString());
    }

    public static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    @Override
    public void close() {
        try {
            httpClient.close();
        } catch (Exception e) {
            runContext.logger().warn("Failed to close Langfuse HTTP client: {}", e.getMessage());
        }
    }
}
