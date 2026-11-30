package com.aether.gateway.quota;

import com.aether.gateway.core.domain.SessionLimits;
import com.aether.gateway.core.port.SessionLimitsPort;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.UUID;

public class JdbcSessionLimits implements SessionLimitsPort {

    private final JdbcClient jdbcClient;

    public JdbcSessionLimits(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public SessionLimits limitsFor(String keyId) {
        return jdbcClient.sql("""
                        SELECT max_spend_usd, max_turns, max_tokens, tool_loop_threshold
                        FROM api_key_session_limits
                        WHERE api_key_id = :keyId
                        """)
                .param("keyId", UUID.fromString(keyId))
                .query((rs, rowNum) -> new SessionLimits(
                        rs.getBigDecimal("max_spend_usd"),
                        (Long) rs.getObject("max_turns"),
                        (Long) rs.getObject("max_tokens"),
                        (Integer) rs.getObject("tool_loop_threshold")))
                .optional()
                .orElse(SessionLimits.NONE);
    }

    @Override
    public void update(String keyId, SessionLimits limits) {
        jdbcClient.sql("""
                        INSERT INTO api_key_session_limits (api_key_id, max_spend_usd, max_turns, max_tokens, tool_loop_threshold)
                        VALUES (:keyId, :maxSpendUsd, :maxTurns, :maxTokens, :toolLoopThreshold)
                        ON CONFLICT (api_key_id) DO UPDATE SET
                            max_spend_usd = EXCLUDED.max_spend_usd,
                            max_turns = EXCLUDED.max_turns,
                            max_tokens = EXCLUDED.max_tokens,
                            tool_loop_threshold = EXCLUDED.tool_loop_threshold,
                            updated_at = now()
                        """)
                .param("keyId", UUID.fromString(keyId))
                .param("maxSpendUsd", limits.maxSpendUsd())
                .param("maxTurns", limits.maxTurns())
                .param("maxTokens", limits.maxTokens())
                .param("toolLoopThreshold", limits.toolLoopThreshold())
                .update();
    }
}
