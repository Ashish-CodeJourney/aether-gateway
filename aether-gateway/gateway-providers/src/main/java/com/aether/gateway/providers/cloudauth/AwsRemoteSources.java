package com.aether.gateway.providers.cloudauth;

import com.aether.gateway.core.sigv4.AwsCredentials;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.w3c.dom.Document;
import org.xml.sax.SAXException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

final class AwsRemoteSources {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration METADATA_TIMEOUT = Duration.ofSeconds(1);
    private static final String IMDS_TOKEN_TTL_SECONDS = "21600";
    private static final Set<String> CONTAINER_HTTP_HOSTS = Set.of(
            "localhost", "127.0.0.1", "[::1]", "169.254.170.2", "169.254.170.23", "[fd00:ec2::23]");

    private AwsRemoteSources() {
    }

    static AwsCredentialSource webIdentity(Map<String, String> env, AwsCredentialEndpoints endpoints, RestClient.Builder restBuilder) {
        RestClient rest = restBuilder.build();
        return () -> {
            Optional<String> tokenFile = AwsStaticSources.nonBlank(env.get("AWS_WEB_IDENTITY_TOKEN_FILE"));
            Optional<String> roleArn = AwsStaticSources.nonBlank(env.get("AWS_ROLE_ARN"));
            if (tokenFile.isEmpty() || roleArn.isEmpty()) {
                return Optional.empty();
            }
            var form = new LinkedMultiValueMap<String, String>();
            form.add("Action", "AssumeRoleWithWebIdentity");
            form.add("Version", "2011-06-15");
            form.add("RoleArn", roleArn.get());
            form.add("RoleSessionName", AwsStaticSources.nonBlank(env.get("AWS_ROLE_SESSION_NAME")).orElse("aether-gateway"));
            form.add("WebIdentityToken", readStripped(Path.of(tokenFile.get())));
            byte[] response = rest.post()
                    .uri(URI.create(endpoints.stsFor(env)))
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(byte[].class);
            return Optional.of(fromStsXml(response));
        };
    }

    static AwsCredentialSource container(Map<String, String> env, AwsCredentialEndpoints endpoints, RestClient.Builder restBuilder) {
        RestClient rest = restBuilder.build();
        return () -> {
            Optional<String> uri = AwsStaticSources.nonBlank(env.get("AWS_CONTAINER_CREDENTIALS_RELATIVE_URI"))
                    .map(relative -> endpoints.containerBase() + relative)
                    .or(() -> AwsStaticSources.nonBlank(env.get("AWS_CONTAINER_CREDENTIALS_FULL_URI")).map(AwsRemoteSources::checkedFullUri));
            if (uri.isEmpty()) {
                return Optional.empty();
            }
            Optional<String> authorization = AwsStaticSources.nonBlank(env.get("AWS_CONTAINER_AUTHORIZATION_TOKEN_FILE"))
                    .map(file -> readStripped(Path.of(file)))
                    .or(() -> AwsStaticSources.nonBlank(env.get("AWS_CONTAINER_AUTHORIZATION_TOKEN")));
            JsonNode response = rest.get()
                    .uri(URI.create(uri.get()))
                    .headers(headers -> authorization.ifPresent(value -> headers.set("Authorization", value)))
                    .retrieve()
                    .body(JsonNode.class);
            return Optional.of(fromMetadataJson(response));
        };
    }

    static AwsCredentialSource instanceMetadata(Map<String, String> env, AwsCredentialEndpoints endpoints, RestClient.Builder restBuilder) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(METADATA_TIMEOUT);
        factory.setReadTimeout(METADATA_TIMEOUT);
        RestClient rest = restBuilder.clone().requestFactory(factory).build();
        String base = endpoints.instanceMetadataBase();
        return () -> {
            if ("true".equalsIgnoreCase(env.getOrDefault("AWS_EC2_METADATA_DISABLED", "").strip())) {
                return Optional.empty();
            }
            try {
                String token = rest.put()
                        .uri(URI.create(base + "/latest/api/token"))
                        .header("X-aws-ec2-metadata-token-ttl-seconds", IMDS_TOKEN_TTL_SECONDS)
                        .retrieve()
                        .body(String.class);
                String role = rest.get()
                        .uri(URI.create(base + "/latest/meta-data/iam/security-credentials/"))
                        .header("X-aws-ec2-metadata-token", token)
                        .retrieve()
                        .body(String.class);
                if (role == null || role.isBlank()) {
                    return Optional.empty();
                }
                JsonNode response = rest.get()
                        .uri(URI.create(base + "/latest/meta-data/iam/security-credentials/" + role.strip().lines().findFirst().orElse("")))
                        .header("X-aws-ec2-metadata-token", token)
                        .retrieve()
                        .body(JsonNode.class);
                return Optional.of(fromMetadataJson(response));
            } catch (RestClientException e) {
                if (Thread.currentThread().isInterrupted()) {
                    throw e;
                }
                return Optional.empty();
            }
        };
    }

    private static String checkedFullUri(String fullUri) {
        URI uri = URI.create(fullUri);
        boolean https = "https".equals(uri.getScheme());
        boolean allowedHttp = "http".equals(uri.getScheme()) && uri.getHost() != null && CONTAINER_HTTP_HOSTS.contains(uri.getHost());
        if (!https && !allowedHttp) {
            throw new IllegalArgumentException("AWS_CONTAINER_CREDENTIALS_FULL_URI must use https, a loopback address or the "
                    + "ECS/EKS container credential address; got host " + uri.getHost());
        }
        return fullUri;
    }

    private static Expiring<AwsCredentials> fromMetadataJson(JsonNode node) {
        return new Expiring<>(
                new AwsCredentials(node.path("AccessKeyId").asString(), node.path("SecretAccessKey").asString(), node.path("Token").asString(null)),
                Instant.parse(node.path("Expiration").asString()));
    }

    private static Expiring<AwsCredentials> fromStsXml(byte[] xml) {
        Document document = parseXml(xml);
        return new Expiring<>(
                new AwsCredentials(text(document, "AccessKeyId"), text(document, "SecretAccessKey"), text(document, "SessionToken")),
                Instant.parse(text(document, "Expiration")));
    }

    private static Document parseXml(byte[] xml) {
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setExpandEntityReferences(false);
            factory.setNamespaceAware(true);
            return factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
        } catch (ParserConfigurationException | SAXException e) {
            throw new IllegalStateException("STS returned an unreadable AssumeRoleWithWebIdentity response", e);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String text(Document document, String element) {
        var nodes = document.getElementsByTagNameNS("*", element);
        if (nodes.getLength() == 0) {
            throw new IllegalStateException("STS response has no " + element);
        }
        return nodes.item(0).getTextContent().strip();
    }

    private static String readStripped(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read credential token file " + file, e);
        }
    }
}
