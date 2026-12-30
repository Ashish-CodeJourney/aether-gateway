package main

import (
	"bytes"
	"flag"
	"fmt"
	"io"
	"log"
	"net/http"
	"strconv"
	"sync/atomic"
	"time"
)

// serveStub is the mock upstream: an OpenAI-format chat completions
// endpoint with a fixed delay, a fixed number of stream chunks and a
// fixed gap between them.
func serveStub(args []string) {
	flags := flag.NewFlagSet("stub", flag.ExitOnError)
	addr := flags.String("addr", ":9000", "listen address")
	delay := flags.Duration("delay", 10*time.Millisecond, "wait before the answer or the first chunk")
	chunks := flags.Int("chunks", 20, "content chunks per stream")
	gap := flags.Duration("gap", 2*time.Millisecond, "wait between chunks")
	_ = flags.Parse(args)
	log.Fatal(http.ListenAndServe(*addr, stubHandler(*delay, *chunks, *gap)))
}

func stubHandler(delay time.Duration, chunks int, gap time.Duration) http.Handler {
	var served atomic.Int64
	started := time.Now().UnixNano()
	mux := http.NewServeMux()
	mux.HandleFunc("/stats", func(w http.ResponseWriter, _ *http.Request) {
		fmt.Fprintf(w, `{"served":%d}`, served.Load())
	})
	mux.HandleFunc("/health", func(w http.ResponseWriter, _ *http.Request) { fmt.Fprint(w, "ok") })
	mux.HandleFunc("/v1/chat/completions", func(w http.ResponseWriter, r *http.Request) {
		request, err := io.ReadAll(r.Body)
		if err != nil {
			return
		}
		id := "chatcmpl-bench-" + strconv.FormatInt(started, 36) + "-" + strconv.FormatInt(served.Add(1), 36)
		time.Sleep(delay)
		if !bytes.Contains(request, []byte(`"stream":true`)) && !bytes.Contains(request, []byte(`"stream": true`)) {
			body := completion(id, chunks)
			w.Header().Set("Content-Type", "application/json")
			w.Header().Set("Content-Length", strconv.Itoa(len(body)))
			_, _ = w.Write(body)
			return
		}
		stream(w, id, chunks, gap, bytes.Contains(request, []byte(`"include_usage"`)))
	})
	return mux
}

func completion(id string, chunks int) []byte {
	text := bytes.Repeat([]byte("tok "), chunks)
	return []byte(fmt.Sprintf(`{"id":"%s","object":"chat.completion","created":1700000000,"model":"mock",`+
		`"choices":[{"index":0,"message":{"role":"assistant","content":"%s"},"finish_reason":"stop"}],`+
		`"usage":{"prompt_tokens":8,"completion_tokens":%d,"total_tokens":%d}}`, id, text, chunks, 8+chunks))
}

func stream(w http.ResponseWriter, id string, chunks int, gap time.Duration, usage bool) {
	chunkHead := `data: {"id":"` + id + `","object":"chat.completion.chunk","created":1700000000,"model":"mock",`
	w.Header().Set("Content-Type", "text/event-stream")
	flusher := w.(http.Flusher)
	send := func(event string) {
		_, _ = io.WriteString(w, event+"\n\n")
		flusher.Flush()
	}
	for i := 0; i < chunks; i++ {
		if i > 0 && gap > 0 {
			time.Sleep(gap)
		}
		role := ""
		if i == 0 {
			role = `"role":"assistant",`
		}
		send(chunkHead + `"choices":[{"index":0,"delta":{` + role + `"content":"tok "},"finish_reason":null}]}`)
	}
	send(chunkHead + `"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}`)
	if usage {
		send(chunkHead + fmt.Sprintf(`"choices":[],"usage":{"prompt_tokens":8,"completion_tokens":%d,"total_tokens":%d}}`, chunks, 8+chunks))
	}
	send("data: [DONE]")
}
