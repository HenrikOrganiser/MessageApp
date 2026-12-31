package server

import (
	"bytes"
	"context"
	"crypto"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"strings"
	"sync"
	"time"
)

// FCM sends empty wake-up signals through Google's Firebase service.
type FCM struct {
	project, email, tokenURL, sendURL string
	key                               *rsa.PrivateKey
	client                            *http.Client

	mu      sync.Mutex
	token   string
	expires time.Time
}

// NewFCM reads the service account file from the Firebase console. The file
// stays on the Pi.
func NewFCM(path string) (*FCM, error) {
	raw, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	var sa struct {
		ProjectID   string `json:"project_id"`
		PrivateKey  string `json:"private_key"`
		ClientEmail string `json:"client_email"`
		TokenURI    string `json:"token_uri"`
	}
	if err := json.Unmarshal(raw, &sa); err != nil {
		return nil, errors.New("the Firebase key file can't be read")
	}
	block, _ := pem.Decode([]byte(sa.PrivateKey))
	if block == nil || sa.ProjectID == "" || sa.TokenURI == "" {
		return nil, errors.New("this isn't a Firebase key file")
	}
	k, err := x509.ParsePKCS8PrivateKey(block.Bytes)
	if err != nil {
		return nil, err
	}
	rk, ok := k.(*rsa.PrivateKey)
	if !ok {
		return nil, errors.New("unexpected key type in the Firebase key file")
	}
	return &FCM{project: sa.ProjectID, email: sa.ClientEmail, tokenURL: sa.TokenURI, key: rk,
		sendURL: "https://fcm.googleapis.com/v1/projects/" + url.PathEscape(sa.ProjectID) + "/messages:send",
		client:  &http.Client{Timeout: 20 * time.Second}}, nil
}

func (f *FCM) accessToken(ctx context.Context) (string, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	now := time.Now()
	if f.token != "" && now.Before(f.expires) {
		return f.token, nil
	}
	enc := base64.RawURLEncoding
	claims, err := json.Marshal(map[string]any{"iss": f.email, "aud": f.tokenURL,
		"scope": "https://www.googleapis.com/auth/firebase.messaging", "iat": now.Unix(), "exp": now.Add(time.Hour).Unix()})
	if err != nil {
		return "", err
	}
	text := enc.EncodeToString([]byte(`{"alg":"RS256","typ":"JWT"}`)) + "." + enc.EncodeToString(claims)
	sum := sha256.Sum256([]byte(text))
	sig, err := rsa.SignPKCS1v15(rand.Reader, f.key, crypto.SHA256, sum[:])
	if err != nil {
		return "", err
	}
	form := url.Values{"grant_type": {"urn:ietf:params:oauth:grant-type:jwt-bearer"}, "assertion": {text + "." + enc.EncodeToString(sig)}}
	req, err := http.NewRequestWithContext(ctx, "POST", f.tokenURL, strings.NewReader(form.Encode()))
	if err != nil {
		return "", err
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	resp, err := f.client.Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	var out struct {
		AccessToken string `json:"access_token"`
		ExpiresIn   int64  `json:"expires_in"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(&out); err != nil || out.AccessToken == "" {
		return "", fmt.Errorf("Google refused the Firebase key (status %d)", resp.StatusCode)
	}
	f.token, f.expires = out.AccessToken, now.Add(time.Duration(out.ExpiresIn)*time.Second-5*time.Minute)
	return f.token, nil
}

// Wake sends a high-priority signal without any content.
func (f *FCM) Wake(ctx context.Context, device string) (gone bool, err error) {
	token, err := f.accessToken(ctx)
	if err != nil {
		return false, err
	}
	body, err := json.Marshal(map[string]any{"message": map[string]any{
		"token": device, "data": map[string]string{"wake": "1"}, "android": map[string]string{"priority": "HIGH"}}})
	if err != nil {
		return false, err
	}
	req, err := http.NewRequestWithContext(ctx, "POST", f.sendURL, bytes.NewReader(body))
	if err != nil {
		return false, err
	}
	req.Header.Set("Authorization", "Bearer "+token)
	req.Header.Set("Content-Type", "application/json")
	resp, err := f.client.Do(req)
	if err != nil {
		return false, err
	}
	defer resp.Body.Close()
	if resp.StatusCode == 200 {
		return false, nil
	}
	msg, _ := io.ReadAll(io.LimitReader(resp.Body, 4096))
	return resp.StatusCode == 404 || strings.Contains(string(msg), "UNREGISTERED"),
		fmt.Errorf("Google answered %d", resp.StatusCode)
}
