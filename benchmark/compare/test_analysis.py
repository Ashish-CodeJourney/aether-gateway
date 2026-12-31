import unittest

import analysis


def result(rate=100.0, achieved=100.0, errors=0, dropped=0, p99=10.0):
    return {"rate": rate, "achieved_rps": achieved, "errors": errors,
            "dropped": dropped, "latency_ms": {"p99": p99}}


class SpreadTest(unittest.TestCase):
    def test_reports_median_and_range(self):
        self.assertEqual(analysis.spread([3.0, 1.0, 2.0]), (2.0, 1.0, 3.0))


class CompareTest(unittest.TestCase):
    def test_overlapping_ranges_are_no_measurable_difference(self):
        verdict = analysis.compare([100, 110, 105], [108, 120, 109], higher_is_better=True)
        self.assertEqual(verdict["verdict"], "no difference measurable")

    def test_separated_ranges_name_the_direction(self):
        self.assertEqual(analysis.compare([100, 101, 102], [120, 121, 122], True)["verdict"], "better")
        self.assertEqual(analysis.compare([100, 101, 102], [120, 121, 122], False)["verdict"], "worse")

    def test_reports_the_change_of_medians_in_percent(self):
        self.assertAlmostEqual(analysis.compare([100, 100, 100], [90, 90, 90], True)["delta_pct"], -10.0)

    def test_a_single_repetition_cannot_establish_a_difference(self):
        self.assertEqual(analysis.compare([100], [50], True)["verdict"], "no difference measurable")


class GateTest(unittest.TestCase):
    def test_fails_on_a_clear_regression_beyond_ten_percent(self):
        self.assertEqual(analysis.gate([100, 101, 102], [80, 81, 82], higher_is_better=True), "fail")

    def test_passes_a_regression_within_ten_percent(self):
        self.assertEqual(analysis.gate([100, 101, 102], [95, 96, 97], True), "pass")

    def test_a_large_change_inside_the_noise_is_inconclusive(self):
        self.assertEqual(analysis.gate([100, 130, 160], [90, 101, 140], True), "inconclusive")

    def test_latency_regresses_upwards(self):
        self.assertEqual(analysis.gate([2.0, 2.1, 2.2], [3.0, 3.1, 3.2], False), "fail")

    def test_an_improvement_passes(self):
        self.assertEqual(analysis.gate([100, 101, 102], [150, 151, 152], True), "pass")


class AddedTest(unittest.TestCase):
    def test_subtracts_the_direct_run_of_the_same_repetition(self):
        self.assertEqual(analysis.added({1: 12.0, 2: 15.0}, {1: 10.0, 2: 11.0}), [2.0, 4.0])


class ForeignLoadTest(unittest.TestCase):
    def test_is_what_the_host_spent_beyond_the_benchmarks_own_containers(self):
        self.assertAlmostEqual(analysis.foreign_cores(5.0, [2.0, 1.5, 0.2]), 1.3)

    def test_is_never_negative(self):
        self.assertEqual(analysis.foreign_cores(1.0, [1.2]), 0.0)


class SustainedTest(unittest.TestCase):
    def test_accepts_a_clean_run_under_the_bound(self):
        self.assertTrue(analysis.sustained(result(), p99_bound_ms=100))

    def test_rejects_errors_drops_slow_tails_and_shortfall(self):
        for bad in (result(errors=1), result(dropped=1), result(p99=101), result(achieved=98)):
            self.assertFalse(analysis.sustained(bad, p99_bound_ms=100), bad)


class SearchTest(unittest.TestCase):
    def test_finds_the_highest_passing_rate(self):
        found = analysis.search_max_rate(lambda rate: rate <= 730, start=100, bisections=5)
        self.assertTrue(700 <= found <= 730, found)

    def test_searches_downwards_when_the_start_fails(self):
        found = analysis.search_max_rate(lambda rate: rate <= 30, start=100, bisections=5)
        self.assertTrue(27 <= found <= 30, found)

    def test_reports_zero_when_nothing_passes(self):
        self.assertEqual(analysis.search_max_rate(lambda rate: False, start=100, bisections=3), 0)


if __name__ == "__main__":
    unittest.main()
