package com.aether.gateway.observability.audit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class AzureBlobAuditExportAzuriteIntegrationTest {

    private static final String ACCOUNT = "devstoreaccount1";
    private static final String ACCOUNT_KEY =
            "Eby8vdM02xNOcqFlqUwJPLlmEtlCDXJ1OUzFT50uSRZ6IFsuFq2UVErCz4I6tq/K1SZFPTOtr/KBHBeksoGMGw==";
    private static final String CONTAINER = "aether-audit";
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final Pattern NAME = Pattern.compile("<Name>([^<]+)</Name>");
    private static final DateTimeFormatter RFC_1123 =
            DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.ROOT).withZone(ZoneOffset.UTC);

    private static GenericContainer<?> azurite;
    private static URI endpoint;

    @BeforeAll
    static void startAzurite() throws Exception {
        azurite = new GenericContainer<>("mcr.microsoft.com/azure-storage/azurite:latest")
                .withCommand("azurite-blob", "--blobHost", "0.0.0.0", "--skipApiVersionCheck")
                .withExposedPorts(10000)
                .waitingFor(Wait.forListeningPort());
        azurite.start();
        endpoint = URI.create("http://" + azurite.getHost() + ":" + azurite.getMappedPort(10000) + "/" + ACCOUNT);
        assertThat(send("PUT", "/" + CONTAINER, "restype=container", "\nrestype:container").statusCode()).isEqualTo(201);
    }

    @AfterAll
    static void stopAzurite() {
        azurite.stop();
    }

    private static HttpResponse<byte[]> send(String method, String path, String query, String canonicalQuery) throws Exception {
        String date = RFC_1123.format(Clock.systemUTC().instant());
        String fullPath = endpoint.getRawPath() + path;
        String stringToSign = method + "\n\n\n\n\n\n\n\n\n\n\n\n"
                + "x-ms-date:" + date + "\nx-ms-version:" + AzureBlobObjectStore.API_VERSION + "\n"
                + "/" + ACCOUNT + fullPath + canonicalQuery;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(Base64.getDecoder().decode(ACCOUNT_KEY), "HmacSHA256"));
        String signature = Base64.getEncoder().encodeToString(mac.doFinal(stringToSign.getBytes(StandardCharsets.UTF_8)));
        HttpRequest request = HttpRequest.newBuilder(endpoint.resolve(fullPath + (query.isEmpty() ? "" : "?" + query)))
                .header("x-ms-date", date)
                .header("x-ms-version", AzureBlobObjectStore.API_VERSION)
                .header("Authorization", "SharedKey " + ACCOUNT + ":" + signature)
                .method(method, HttpRequest.BodyPublishers.noBody())
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    private static List<String> keys(String prefix) throws Exception {
        String listing = new String(send("GET", "/" + CONTAINER, "restype=container&comp=list&prefix=" + prefix,
                "\ncomp:list\nprefix:" + prefix + "\nrestype:container").body(), StandardCharsets.UTF_8);
        return NAME.matcher(listing).results().map(match -> match.group(1)).filter(name -> name.startsWith(prefix)).sorted().toList();
    }

    private static byte[] object(String key) throws Exception {
        return send("GET", "/" + CONTAINER + "/" + key, "", "").body();
    }

    @Test
    void writesCompleteHourlyFilesWhoseChecksumsFormAValidChain() throws Exception {
        String prefix = "audit/" + UUID.randomUUID();
        AzureBlobObjectStore store = new AzureBlobObjectStore(
                new AzureBlobObjectStore.Settings(endpoint, ACCOUNT, CONTAINER, ACCOUNT_KEY), Duration.ofSeconds(10), Clock.systemUTC());

        AuditChainAssertions.exportThreeHours(store, prefix);

        List<String> keys = keys(prefix);
        assertThat(keys).containsExactlyElementsOf(AuditChainAssertions.expectedKeys(prefix));
        AuditChainAssertions.assertValidChain(keys, AzureBlobAuditExportAzuriteIntegrationTest::object);
    }
}
