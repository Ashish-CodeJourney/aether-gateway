"""Pure functions behind the verdicts in the benchmark summary."""
from statistics import median

NO_DIFFERENCE = "no difference measurable"


def spread(values):
    return median(values), min(values), max(values)


def _overlap(before, after):
    return max(min(before), min(after)) <= min(max(before), max(after))


def _delta_pct(before, after):
    base = median(before)
    return 0.0 if base == 0 else (median(after) - base) / abs(base) * 100.0


def _is_noise(before, after):
    return min(len(before), len(after)) < 2 or _overlap(before, after)


def compare(before, after, higher_is_better):
    delta = _delta_pct(before, after)
    if _is_noise(before, after):
        return {"delta_pct": delta, "verdict": NO_DIFFERENCE}
    improved = (median(after) > median(before)) == higher_is_better
    return {"delta_pct": delta, "verdict": "better" if improved else "worse"}


def gate(before, after, higher_is_better, threshold_pct=10.0):
    delta = _delta_pct(before, after)
    regression = -delta if higher_is_better else delta
    if regression <= threshold_pct:
        return "pass"
    return "inconclusive" if _is_noise(before, after) else "fail"


def added(proxy_by_rep, direct_by_rep):
    return [proxy_by_rep[rep] - direct_by_rep[rep]
            for rep in sorted(proxy_by_rep) if rep in direct_by_rep]


def sustained(result, p99_bound_ms, min_achieved=0.99):
    return (result["errors"] == 0
            and result["dropped"] == 0
            and result["latency_ms"]["p99"] <= p99_bound_ms
            and result["achieved_rps"] >= result["rate"] * min_achieved)


def search_max_rate(passes, start, bisections, factor=1.6, ceiling=100000, floor=5):
    low, high = 0, None
    rate = start
    while high is None:
        if passes(rate):
            low = rate
            if rate >= ceiling:
                return low
            rate = min(int(rate * factor), ceiling)
        else:
            high = rate
    while low == 0 and high > floor:
        rate = max(high // 2, floor)
        if passes(rate):
            low = rate
        else:
            high = rate
    if low == 0:
        return 0
    for _ in range(bisections):
        rate = (low + high) // 2
        if rate in (low, high):
            break
        if passes(rate):
            low = rate
        else:
            high = rate
    return low


def foreign_cores(host_cores, own_cores):
    return max(0.0, host_cores - sum(own_cores))
