package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.experiment.ArmStats;

import java.util.List;

/** Every A/B arm's requests, errors, latency and cost, totalled from the request log, ordered by route then arm. */
public interface AbArmStatsQueryPort {
    List<ArmStats> abArmStats();
}
