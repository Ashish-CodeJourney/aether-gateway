package main

import "testing"

func TestPercentileUsesNearestRank(t *testing.T) {
	values := []float64{5, 1, 4, 2, 3, 6, 7, 8, 9, 10}
	got := percentiles(values)
	if got.P50 != 5 || got.P95 != 10 || got.P99 != 10 || got.Max != 10 {
		t.Fatalf("got %+v", got)
	}
}

func TestPercentileOfNothingIsZero(t *testing.T) {
	if got := percentiles(nil); got != (Percentiles{}) {
		t.Fatalf("got %+v", got)
	}
}

func TestStreamNeedsContentAndATerminator(t *testing.T) {
	content := `data: {"choices":[{"delta":{"content":"tok "}}]}`
	cases := map[string]struct {
		lines []string
		ok    bool
	}{
		"complete":      {[]string{content, "", "data: [DONE]"}, true},
		"no terminator": {[]string{content}, false},
		"no content":    {[]string{`data: {"choices":[{"delta":{"role":"assistant","content":""}}]}`, "data: [DONE]"}, false},
		"error event":   {[]string{content, `data: {"error":{"message":"x"}}`, "data: [DONE]"}, false},
	}
	for name, c := range cases {
		var s streamState
		for _, line := range c.lines {
			s.consume([]byte(line))
		}
		if s.complete() != c.ok {
			t.Errorf("%s: complete=%v", name, s.complete())
		}
	}
}
