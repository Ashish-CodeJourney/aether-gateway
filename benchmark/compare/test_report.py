import unittest

import report


def window(rps, p99):
    return {"achieved_rps": rps, "errors": 0, "dropped": 0,
            "latency_ms": {"p50": p99 / 2, "p95": p99, "p99": p99}}


def runs(rps, p99s):
    return {rep: window(rps + rep, p99) for rep, p99 in enumerate(p99s, 1)}


class ComparisonTest(unittest.TestCase):
    def data(self, head_rps, head_p99):
        return {
            "direct": {"calls": {"closed-8": runs(1000, [1.0, 1.0, 1.0])}},
            "base-abc-lite": {"calls": {"closed-8": runs(500, [3.0, 3.1, 3.2])}},
            "head-lite": {"calls": {"closed-8": runs(head_rps, head_p99)}},
        }

    def rows(self, head_rps, head_p99):
        return {row["metric"]: row for row in
                report.comparisons(self.data(head_rps, head_p99), "head-lite", "base-abc-lite")}

    def test_gates_requests_per_second_and_gateway_overhead(self):
        rows = self.rows(300, [5.0, 5.1, 5.2])
        self.assertEqual(rows["requests/s"]["gate"], "fail")
        self.assertEqual(rows["p99 added ms"]["gate"], "fail")

    def test_latency_is_reported_but_the_gate_is_on_the_overhead(self):
        rows = self.rows(500, [3.0, 3.1, 3.2])
        self.assertEqual(rows["p99 added ms"]["gate"], "pass")
        self.assertIsNone(rows["p99 ms"]["gate"])
        self.assertEqual(rows["p50 ms"]["verdict"], "no difference measurable")

    def test_offered_rate_throughput_is_not_gated(self):
        data = self.data(500, [3.0, 3.1, 3.2])
        for variant in data.values():
            variant["calls"] = {"open-100": variant["calls"]["closed-8"]}
        metrics = [row["metric"] for row in report.comparisons(data, "head-lite", "base-abc-lite")]
        self.assertNotIn("requests/s", metrics)


if __name__ == "__main__":
    unittest.main()
