package com.ecommerce.FerreViky.health;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.boot.actuate.info.Info;
import org.springframework.boot.actuate.info.InfoContributor;
import org.springframework.stereotype.Component;

@Component
public class InstanceInfoContributor implements InfoContributor {

    private final Map<String, Object> instance;

    public InstanceInfoContributor() {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("hostname", firstNonBlank(System.getenv("HOSTNAME"), "unknown"));

        String metadataUri = System.getenv("ECS_CONTAINER_METADATA_URI_V4");
        if (metadataUri != null && !metadataUri.isBlank()) {
            readEcsTaskMetadata(metadataUri, details);
        }

        this.instance = Map.copyOf(details);
    }

    @Override
    public void contribute(Info.Builder builder) {
        builder.withDetail("instance", instance);
    }

    private void readEcsTaskMetadata(
            String metadataUri,
            Map<String, Object> details) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(metadataUri + "/task"))
                    .timeout(Duration.ofSeconds(1))
                    .GET()
                    .build();

            HttpResponse<String> response = HttpClient.newHttpClient().send(
                    request,
                    HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() != 200) {
                return;
            }

            String body = response.body();
            String taskArn = jsonString(body, "TaskARN");
            if (taskArn != null) {
                details.put("ecsTaskId", taskArn.substring(taskArn.lastIndexOf('/') + 1));
                details.put("ecsTaskArn", taskArn);
            }
            putJsonString(details, "ecsCluster", body, "Cluster");
            putJsonString(details, "availabilityZone", body, "AvailabilityZone");
        } catch (Exception ignored) {
            // The app can run locally or outside ECS; metadata is informational only.
        }
    }

    private void putJsonString(
            Map<String, Object> details,
            String key,
            String json,
            String field) {
        String value = jsonString(json, field);
        if (value != null) {
            details.put(key, value);
        }
    }

    private String jsonString(String json, String field) {
        Pattern pattern = Pattern.compile(
                "\"" + Pattern.quote(field) + "\"\\s*:\\s*\"([^\"]+)\"");
        Matcher matcher = pattern.matcher(json);
        if (!matcher.find()) {
            return null;
        }
        String value = matcher.group(1);
        return value.isBlank() ? null : value;
    }

    private String firstNonBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
