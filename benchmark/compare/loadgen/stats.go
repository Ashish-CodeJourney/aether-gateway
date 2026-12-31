package main

import (
	"bytes"
	"math"
	"sort"
)

type Percentiles struct {
	P50 float64 `json:"p50"`
	P95 float64 `json:"p95"`
	P99 float64 `json:"p99"`
	Max float64 `json:"max"`
}

func percentiles(values []float64) Percentiles {
	if len(values) == 0 {
		return Percentiles{}
	}
	sorted := append([]float64(nil), values...)
	sort.Float64s(sorted)
	rank := func(p float64) float64 {
		return sorted[int(math.Ceil(p*float64(len(sorted))))-1]
	}
	return Percentiles{P50: rank(0.50), P95: rank(0.95), P99: rank(0.99), Max: sorted[len(sorted)-1]}
}

// streamState follows one server-sent-events response line by line.
type streamState struct {
	contentChunks int
	done          bool
	failed        bool
}

var (
	dataPrefix   = []byte("data:")
	doneMarker   = []byte("[DONE]")
	errorMarker  = []byte(`"error":{`)
	contentKey   = []byte(`"content":"`)
	emptyContent = []byte(`"content":""`)
)

// consume reports whether the line carried answer text.
func (s *streamState) consume(line []byte) bool {
	if !bytes.HasPrefix(line, dataPrefix) {
		return false
	}
	payload := bytes.TrimSpace(line[len(dataPrefix):])
	switch {
	case bytes.Equal(payload, doneMarker):
		s.done = true
	case bytes.Contains(payload, errorMarker):
		s.failed = true
	case bytes.Contains(payload, contentKey) && !bytes.Contains(payload, emptyContent):
		s.contentChunks++
		return true
	}
	return false
}

func (s *streamState) complete() bool {
	return s.done && !s.failed && s.contentChunks > 0
}
