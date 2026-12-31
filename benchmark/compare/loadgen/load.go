package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"runtime"
	"sync"
	"time"
)

type target struct {
	client *http.Client
	url    string
	key    string
	body   []byte
	stream bool
}

type sample struct {
	start   time.Time
	latency float64
	first   float64
	failure string
}

// Report is what one measured window produced.
type Report struct {
	Mode        string         `json:"mode"`
	Stream      bool           `json:"stream"`
	Concurrency int            `json:"concurrency"`
	Rate        float64        `json:"rate"`
	Seconds     float64        `json:"seconds"`
	Requests    int            `json:"requests"`
	OK          int            `json:"ok"`
	Errors      int            `json:"errors"`
	ErrorKinds  map[string]int `json:"error_kinds"`
	Dropped     int            `json:"dropped"`
	Warmup      int            `json:"warmup_requests"`
	Sent        int            `json:"sent"`
	Achieved    float64        `json:"achieved_rps"`
	Latency     Percentiles    `json:"latency_ms"`
	FirstChunk  Percentiles    `json:"first_chunk_ms"`
	SendLag     Percentiles    `json:"send_lag_ms"`
	StartUnix   float64        `json:"window_start_unix"`
}

func millis(d time.Duration) float64 { return float64(d) / float64(time.Millisecond) }

// send issues one request; latency is counted from the given start, which
// in the open loop is the time the request was due, not the time it left.
func (t *target) send(start time.Time) sample {
	s := sample{start: start}
	fail := func(kind string) sample {
		s.failure = kind
		s.latency = millis(time.Since(start))
		return s
	}
	request, err := http.NewRequestWithContext(context.Background(), http.MethodPost, t.url, bytes.NewReader(t.body))
	if err != nil {
		return fail("request")
	}
	request.Header.Set("Content-Type", "application/json")
	if t.key != "" {
		request.Header.Set("Authorization", "Bearer "+t.key)
	}
	response, err := t.client.Do(request)
	if err != nil {
		if os.IsTimeout(err) {
			return fail("timeout")
		}
		return fail("transport")
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusOK {
		_, _ = io.Copy(io.Discard, response.Body)
		return fail(fmt.Sprintf("http_%d", response.StatusCode))
	}
	if !t.stream {
		body, err := io.ReadAll(response.Body)
		if err != nil {
			return fail("body_read")
		}
		if !bytes.Contains(body, []byte(`"choices"`)) {
			return fail("body_shape")
		}
		s.latency = millis(time.Since(start))
		return s
	}
	var state streamState
	reader := bufio.NewReader(response.Body)
	for {
		line, err := reader.ReadBytes('\n')
		if state.consume(line) && state.contentChunks == 1 {
			s.first = millis(time.Since(start))
		}
		if err == io.EOF {
			break
		}
		if err != nil {
			return fail("stream_read")
		}
	}
	if !state.complete() {
		return fail("stream_incomplete")
	}
	s.latency = millis(time.Since(start))
	return s
}

type collector struct {
	mu      sync.Mutex
	samples []sample
	lags    []float64
}

func (c *collector) add(s sample) {
	c.mu.Lock()
	c.samples = append(c.samples, s)
	c.mu.Unlock()
}

// closedLoop keeps a fixed number of requests in flight.
func closedLoop(t *target, c *collector, concurrency int, until time.Time) {
	var wg sync.WaitGroup
	for i := 0; i < concurrency; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for time.Now().Before(until) {
				c.add(t.send(time.Now()))
			}
		}()
	}
	wg.Wait()
}

// openLoop sends at a constant rate whether or not answers have come back.
// A request that would exceed the in-flight ceiling is counted as dropped.
func openLoop(t *target, c *collector, rate float64, inFlight int, from, until time.Time) (dropped int) {
	var wg sync.WaitGroup
	slots := make(chan struct{}, inFlight)
	began := time.Now()
	for i := 0; ; i++ {
		due := began.Add(time.Duration(float64(i) / rate * float64(time.Second)))
		if !due.Before(until) {
			break
		}
		for wait := time.Until(due); wait > 0; wait = time.Until(due) {
			if wait > 2*time.Millisecond {
				time.Sleep(wait - time.Millisecond)
			} else {
				runtime.Gosched()
			}
		}
		select {
		case slots <- struct{}{}:
		default:
			if !due.Before(from) {
				dropped++
			}
			continue
		}
		wg.Add(1)
		go func() {
			defer wg.Done()
			lag := millis(time.Since(due))
			s := t.send(due)
			<-slots
			c.mu.Lock()
			c.samples = append(c.samples, s)
			c.lags = append(c.lags, lag)
			c.mu.Unlock()
		}()
	}
	wg.Wait()
	return dropped
}

// summarise keeps the requests that belong to the measured window: in the
// closed loop those that finished inside it, in the open loop those that
// were due inside it, however long they took.
func summarise(c *collector, report *Report, from, until time.Time) {
	var latencies, firsts []float64
	completedInside := 0
	report.Sent = len(c.samples)
	for _, s := range c.samples {
		finished := s.start.Add(time.Duration(s.latency * float64(time.Millisecond)))
		belongs := !s.start.Before(from) && s.start.Before(until)
		if report.Mode == "closed" {
			belongs = !finished.Before(from) && finished.Before(until)
		}
		if s.failure == "" && !finished.Before(from) && finished.Before(until) {
			completedInside++
		}
		if !belongs {
			if s.start.Before(from) {
				report.Warmup++
			}
			continue
		}
		report.Requests++
		if s.failure != "" {
			report.Errors++
			report.ErrorKinds[s.failure]++
			continue
		}
		report.OK++
		latencies = append(latencies, s.latency)
		if report.Stream {
			firsts = append(firsts, s.first)
		}
	}
	report.Achieved = float64(completedInside) / report.Seconds
	report.Latency = percentiles(latencies)
	report.FirstChunk = percentiles(firsts)
	report.SendLag = percentiles(c.lags)
}

func runLoad(args []string) {
	flags := flag.NewFlagSet("load", flag.ExitOnError)
	url := flags.String("url", "", "chat completions URL")
	key := flags.String("key", "", "bearer key")
	model := flags.String("model", "bench", "model name sent")
	isStream := flags.Bool("stream", false, "ask for a stream")
	mode := flags.String("mode", "closed", "closed or open")
	concurrency := flags.Int("c", 1, "closed loop: requests in flight")
	rate := flags.Float64("rate", 0, "open loop: requests per second")
	inFlight := flags.Int("max-in-flight", 4000, "open loop: ceiling on requests in flight")
	warmup := flags.Duration("warmup", 10*time.Second, "unrecorded time before the window")
	duration := flags.Duration("duration", 60*time.Second, "measured window")
	timeout := flags.Duration("timeout", 30*time.Second, "per-request limit")
	_ = flags.Parse(args)
	if *url == "" || (*mode == "open" && *rate <= 0) {
		log.Fatal("load needs -url, and -rate in the open loop")
	}

	payload := map[string]any{
		"model":    *model,
		"messages": []map[string]string{{"role": "user", "content": "Say a few tokens."}},
	}
	if *isStream {
		payload["stream"] = true
	}
	body, err := json.Marshal(payload)
	if err != nil {
		log.Fatal(err)
	}
	transport := &http.Transport{MaxIdleConns: 8192, MaxIdleConnsPerHost: 8192, DisableCompression: true}
	t := &target{client: &http.Client{Transport: transport, Timeout: *timeout}, url: *url, key: *key,
		body: body, stream: *isStream}

	c := &collector{}
	from := time.Now().Add(*warmup)
	until := from.Add(*duration)
	report := Report{Mode: *mode, Stream: *isStream, Seconds: duration.Seconds(), ErrorKinds: map[string]int{},
		StartUnix: float64(from.UnixNano()) / 1e9}
	if *mode == "open" {
		report.Rate = *rate
		report.Dropped = openLoop(t, c, *rate, *inFlight, from, until)
	} else {
		report.Concurrency = *concurrency
		closedLoop(t, c, *concurrency, until)
	}
	summarise(c, &report, from, until)
	_ = json.NewEncoder(os.Stdout).Encode(report)
}
