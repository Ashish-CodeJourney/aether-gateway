package com.aether.gateway.quota;

import com.aether.gateway.core.domain.pii.PiiCategory;
import com.aether.gateway.core.domain.pii.PiiMode;
import com.aether.gateway.core.domain.pii.PiiPolicy;
import com.aether.gateway.core.port.PiiPolicyAdminPort;
import com.aether.gateway.core.port.PiiPolicyLookupPort;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class JdbcPiiPolicyRepository implements PiiPolicyLookupPort, PiiPolicyAdminPort {

    private final JdbcClient jdbcClient;

    public JdbcPiiPolicyRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public PiiPolicy policyFor(String keyId) {
        return find(keyId).orElse(PiiPolicy.OFF);
    }

    @Override
    public Optional<PiiPolicy> find(String keyId) {
        return parseId(keyId).flatMap(id -> jdbcClient.sql("SELECT pii_mode, pii_categories FROM api_key WHERE id = :id")
                .param("id", id)
                .query(JdbcPiiPolicyRepository::toPolicy)
                .optional());
    }

    @Override
    public boolean update(String keyId, PiiPolicy policy) {
        return parseId(keyId).map(id -> jdbcClient.sql("UPDATE api_key SET pii_mode = :mode, pii_categories = :categories WHERE id = :id")
                        .param("mode", policy.mode().wireName())
                        .param("categories", policy.categories().stream().map(Enum::name).sorted().toArray(String[]::new))
                        .param("id", id)
                        .update() > 0)
                .orElse(false);
    }

    private static Optional<UUID> parseId(String keyId) {
        try {
            return Optional.of(UUID.fromString(keyId));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static PiiPolicy toPolicy(ResultSet rs, int rowNum) throws SQLException {
        String[] categories = (String[]) rs.getArray("pii_categories").getArray();
        return new PiiPolicy(
                PiiMode.parse(rs.getString("pii_mode")),
                Stream.of(categories).map(PiiCategory::parse).collect(Collectors.toUnmodifiableSet()));
    }
}
