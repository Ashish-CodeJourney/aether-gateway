package com.aether.gateway.quota;

import com.aether.gateway.core.domain.PayloadLimits;
import com.aether.gateway.core.port.PayloadLimitsStorePort;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.Optional;
import java.util.UUID;

public class JdbcPayloadLimitsStore implements PayloadLimitsStorePort {

    private final JdbcClient jdbcClient;

    public JdbcPayloadLimitsStore(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public Optional<PayloadLimits> find(String keyId) {
        return jdbcClient.sql("""
                        SELECT max_tool_result_bytes, max_messages, over_limit_action, keep_recent_turns, max_image_bytes
                        FROM api_key_payload_limits
                        WHERE api_key_id = :keyId
                        """)
                .param("keyId", UUID.fromString(keyId))
                .query((rs, rowNum) -> new PayloadLimits(
                        (Integer) rs.getObject("max_tool_result_bytes"),
                        (Integer) rs.getObject("max_messages"),
                        PayloadLimits.OverLimitAction.valueOf(rs.getString("over_limit_action")),
                        rs.getInt("keep_recent_turns"),
                        (Long) rs.getObject("max_image_bytes")))
                .optional();
    }

    @Override
    public void save(String keyId, PayloadLimits limits) {
        jdbcClient.sql("""
                        INSERT INTO api_key_payload_limits (api_key_id, max_tool_result_bytes, max_messages, over_limit_action, keep_recent_turns, max_image_bytes)
                        VALUES (:keyId, :maxToolResultBytes, :maxMessages, :action, :keepRecentTurns, :maxImageBytes)
                        ON CONFLICT (api_key_id) DO UPDATE SET
                            max_tool_result_bytes = EXCLUDED.max_tool_result_bytes,
                            max_messages = EXCLUDED.max_messages,
                            over_limit_action = EXCLUDED.over_limit_action,
                            keep_recent_turns = EXCLUDED.keep_recent_turns,
                            max_image_bytes = EXCLUDED.max_image_bytes,
                            updated_at = now()
                        """)
                .param("keyId", UUID.fromString(keyId))
                .param("maxToolResultBytes", limits.maxToolResultBytes())
                .param("maxMessages", limits.maxMessages())
                .param("action", limits.action().name())
                .param("keepRecentTurns", limits.keepRecentTurns())
                .param("maxImageBytes", limits.maxImageBytes())
                .update();
    }
}
