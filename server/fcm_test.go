package server

import (
	"context"
	"crypto/rand"
	"crypto/rsa"
	"crypto/x509"
	"encoding/json"
	"encoding/pem"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestWakeUpSignalIsEmpty(t *testing.T) {
	var body string
	gone := false
	g := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/token" {
			io.WriteString(w, `{"access_token":"tok","expires_in":3600}`)
			return
		}
		b, _ := io.ReadAll(r.Body)
		body = string(b)
		if r.Header.Get("Authorization") != "Bearer tok" {
			t.Error("no access token")
		}
		if gone {
			w.WriteHeader(404)
			io.WriteString(w, `{"error":{"details":[{"errorCode":"UNREGISTERED"}]}}`)
		}
	}))
	defer g.Close()
	k, _ := rsa.GenerateKey(rand.Reader, 2048)
	der, _ := x509.MarshalPKCS8PrivateKey(k)
	sa, _ := json.Marshal(map[string]string{"project_id": "neutral", "client_email": "x@example.com", "token_uri": g.URL + "/token",
		"private_key": string(pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: der}))})
	p := filepath.Join(t.TempDir(), "sa.json")
	os.WriteFile(p, sa, 0o600)
	f, err := NewFCM(p)
	if err != nil {
		t.Fatal(err)
	}
	f.sendURL = g.URL + "/send"
	if gone, err := f.Wake(context.Background(), "device"); gone || err != nil {
		t.Fatal(gone, err)
	}
	if body != `{"message":{"android":{"priority":"HIGH"},"data":{"wake":"1"},"token":"device"}}` {
		t.Fatalf("signal holds more than it should: %s", body)
	}
	gone = true
	if g, err := f.Wake(context.Background(), "device"); !g || err == nil || strings.Contains(err.Error(), "device") {
		t.Fatal(g, err)
	}
}
