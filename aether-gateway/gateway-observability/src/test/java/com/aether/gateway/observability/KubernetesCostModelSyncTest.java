package com.aether.gateway.observability;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class KubernetesCostModelSyncTest {

    private static final Path REPO = Path.of("../..").toAbsolutePath().normalize();

    @Test
    void theCostModelEmbeddedInTheKubernetesConfigMapHasTheSamePricesAsTheSourceFile() throws IOException {
        CostModelYamlParser parser = new CostModelYamlParser();

        var embedded = parser.parse(embeddedCostModel());
        var source = parser.parse(Files.readString(REPO.resolve("aether-gateway/cost-model.yaml")));

        assertThat(embedded)
                .as("k8s/04-configmap.yaml data.cost-model.yaml must match aether-gateway/cost-model.yaml; copy the file into the ConfigMap")
                .isEqualTo(source);
    }

    @Test
    void theHelmChartsDefaultCostModelHasTheSamePricesAsTheSourceFile() throws IOException {
        CostModelYamlParser parser = new CostModelYamlParser();

        var bundled = parser.parse(Files.readString(REPO.resolve("charts/aether-gateway/files/cost-model.yaml")));
        var source = parser.parse(Files.readString(REPO.resolve("aether-gateway/cost-model.yaml")));

        assertThat(bundled)
                .as("charts/aether-gateway/files/cost-model.yaml must match aether-gateway/cost-model.yaml; copy the file into the chart")
                .isEqualTo(source);
    }

    @SuppressWarnings("unchecked")
    private static String embeddedCostModel() throws IOException {
        Map<String, Object> configMap = new Yaml().load(Files.readString(REPO.resolve("k8s/04-configmap.yaml")));
        return ((Map<String, String>) configMap.get("data")).get("cost-model.yaml");
    }
}
