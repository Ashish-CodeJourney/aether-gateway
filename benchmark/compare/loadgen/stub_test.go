package main

import (
	"bytes"
	"net/http/httptest"
	"testing"
)

// A proxy that records requests may key its log by the upstream's response id.
func TestEveryAnswerHasItsOwnId(t *testing.T) {
	handler := stubHandler(0, 2, 0)
	for _, request := range []string{`{}`, `{"stream":true}`} {
		var ids []string
		for i := 0; i < 2; i++ {
			recorder := httptest.NewRecorder()
			handler.ServeHTTP(recorder, httptest.NewRequest("POST", "/v1/chat/completions", bytes.NewBufferString(request)))
			body := recorder.Body.String()
			start := bytes.Index([]byte(body), []byte(`"id":"`)) + len(`"id":"`)
			ids = append(ids, body[start:start+bytes.IndexByte([]byte(body[start:]), '"')])
		}
		if ids[0] == ids[1] {
			t.Errorf("%s: both answers are %s", request, ids[0])
		}
	}
}
