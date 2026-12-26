package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

// DSHBridgeConfig represents an optional zero-host-mutation DSH loopback IPC bridge
// written by an external DSH Cordis bridge plugin (never auto-mutates ~/.dsh).
type DSHBridgeConfig struct {
	URL            string `json:"url"`
	Token          string `json:"token"`
	LeaseID        string `json:"leaseId"`
	LeaseExpiresMs int64  `json:"leaseExpiresAtMs"`
}

// DSHBridge implements 3-tier zero-host-mutation DSH integration (P0-06):
//   - Tier 1: Optional authenticated loopback IPC bridge (send/steer/queue/interrupt/approve)
//   - Tier 2: Live read-only Zstd tailer (capabilities: ["read"])
//   - Tier 3: Honest history-only (capabilities: ["read"])
//
// Lease Decoupling (P0-05): gateway SSE keepalive NEVER renews the DSH bridge lease.
type DSHBridge struct {
	mu           sync.Mutex
	configPath   string
	cfg          *DSHBridgeConfig
	connected    bool
	leaseID      string
	lastCheckMs  int64
	hub          *EventHub
	client       *http.Client
}

func NewDSHBridge(dataDir string, hub *EventHub) *DSHBridge {
	return &DSHBridge{
		configPath: filepath.Join(dataDir, "dsh-bridge.json"),
		hub:        hub,
		client:     &http.Client{Timeout: 4 * time.Second},
	}
}

func validateLoopbackBridgeURL(raw string) (string, error) {
	u, err := url.Parse(strings.TrimSpace(raw))
	if err != nil || u.Scheme != "http" || u.User != nil {
		return "", errors.New("DSH bridge URL must be loopback http://127.0.0.1:<port>")
	}
	host := strings.ToLower(u.Hostname())
	if host != "127.0.0.1" && host != "localhost" && host != "::1" {
		return "", errors.New("DSH bridge URL must target loopback only")
	}
	return strings.TrimRight(u.String(), "/"), nil
}

// Configure sets or clears a Tier-1 DSH bridge endpoint (used by tests or local IPC).
func (b *DSHBridge) Configure(cfg *DSHBridgeConfig) error {
	b.mu.Lock()
	wasConnected := b.connected
	if cfg == nil {
		b.cfg = nil
		b.connected = false
		b.leaseID = ""
		b.mu.Unlock()
		if wasConnected {
			b.emitStateRevoked("bridge_disconnected")
		}
		return nil
	}
	cleanURL, err := validateLoopbackBridgeURL(cfg.URL)
	if err != nil {
		b.mu.Unlock()
		return err
	}
	cp := *cfg
	cp.URL = cleanURL
	b.cfg = &cp
	nowMs := time.Now().UnixMilli()
	b.connected = cp.LeaseExpiresMs == 0 || cp.LeaseExpiresMs > nowMs
	b.leaseID = cp.LeaseID
	b.lastCheckMs = nowMs
	b.mu.Unlock()
	if !b.connected && wasConnected {
		b.emitStateRevoked("lease_expired")
	}
	return nil
}

// Refresh inspects optional env DSH_BRIDGE_URL or <dataDir>/dsh-bridge.json and enforces
// lease expiry without ever renewing it on gateway keepalives.
func (b *DSHBridge) Refresh() (agentState string, caps []string, leaseID string, reason string) {
	b.mu.Lock()
	if b.cfg == nil {
		if envURL := strings.TrimSpace(os.Getenv("DSH_BRIDGE_URL")); envURL != "" {
			if clean, err := validateLoopbackBridgeURL(envURL); err == nil {
				b.cfg = &DSHBridgeConfig{
					URL:     clean,
					Token:   os.Getenv("DSH_BRIDGE_TOKEN"),
					LeaseID: "env-dsh-bridge",
				}
				b.connected = true
				b.leaseID = b.cfg.LeaseID
			}
		} else if raw, err := os.ReadFile(b.configPath); err == nil {
			var fc DSHBridgeConfig
			if json.Unmarshal(raw, &fc) == nil {
				if clean, err := validateLoopbackBridgeURL(fc.URL); err == nil {
					fc.URL = clean
					b.cfg = &fc
					b.leaseID = fc.LeaseID
				}
			}
		}
	}

	nowMs := time.Now().UnixMilli()
	wasConnected := b.connected
	if b.cfg != nil {
		if b.cfg.LeaseExpiresMs > 0 && nowMs >= b.cfg.LeaseExpiresMs {
			b.connected = false
			b.mu.Unlock()
			if wasConnected {
				b.emitStateRevoked("lease_expired")
			}
			return "history-only", []string{"read"}, "", "dsh bridge lease expired"
		}
		if b.connected {
			id := b.leaseID
			b.mu.Unlock()
			return "live-connected", []string{"read", "send", "steer", "queue", "interrupt", "approve"}, id, ""
		}
	}
	b.mu.Unlock()
	return "history-only", []string{"read"}, "", "read-only Zstd log mode (no DSH bridge connected)"
}

// DropLease immediately revokes DSH write/approve capabilities and broadcasts SSE state event (P0-05).
func (b *DSHBridge) DropLease(reason string) {
	b.mu.Lock()
	was := b.connected
	b.connected = false
	b.leaseID = ""
	b.mu.Unlock()
	if was {
		b.emitStateRevoked(reason)
	}
}

func (b *DSHBridge) emitStateRevoked(reason string) {
	if b.hub == nil {
		return
	}
	b.hub.Publish("summary", "dsh", "", "state", map[string]any{
		"agent":        "dsh",
		"agentState":   "history-only",
		"capabilities": []string{"read"},
		"reason":       reason,
	})
}

type dshDispatchResult struct {
	Accepted      bool   `json:"accepted"`
	State         string `json:"state"`
	EvidenceType  string `json:"evidenceType"`
	TurnID        string `json:"turnId"`
	SourceEventID string `json:"sourceEventId"`
	ErrorCode     string `json:"errorCode"`
	ErrorMessage  string `json:"errorMessage"`
}

// Dispatch forwards send/steer/queue/interrupt to a live Tier-1 DSH bridge.
// If the bridge fails/disconnects, DropLease is called immediately and state="unknown" or "failed" is returned.
func (b *DSHBridge) Dispatch(ctx context.Context, sessionID, action, commandID string, payload map[string]any) (dshDispatchResult, error) {
	state, _, _, _ := b.Refresh()
	if state != "live-connected" {
		return dshDispatchResult{}, errors.New("DSH live bridge not connected (history-only)")
	}
	b.mu.Lock()
	cfg := b.cfg
	b.mu.Unlock()
	if cfg == nil {
		return dshDispatchResult{}, errors.New("DSH live bridge not configured")
	}

	body, _ := json.Marshal(map[string]any{
		"commandId": commandID,
		"sessionId": sessionID,
		"action":    action,
		"payload":   payload,
	})
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, cfg.URL+"/dispatch", bytes.NewReader(body))
	if err != nil {
		return dshDispatchResult{}, err
	}
	req.Header.Set("Content-Type", "application/json")
	if cfg.Token != "" {
		req.Header.Set("Authorization", "Bearer "+cfg.Token)
	}
	resp, err := b.client.Do(req)
	if err != nil {
		b.DropLease("bridge_transport_error")
		return dshDispatchResult{
			State:        "unknown",
			EvidenceType: "none",
			ErrorCode:    "bridge_disconnected",
			ErrorMessage: "DSH bridge disconnected during dispatch",
		}, fmt.Errorf("dsh bridge error: %w", err)
	}
	defer resp.Body.Close()

	var out dshDispatchResult
	if err := json.NewDecoder(resp.Body).Decode(&out); err != nil {
		return dshDispatchResult{
			State:        "unknown",
			EvidenceType: "none",
			ErrorCode:    "invalid_bridge_response",
			ErrorMessage: "DSH bridge returned malformed response",
		}, err
	}
	if resp.StatusCode >= 400 {
		if out.State == "" {
			out.State = "rejected"
			out.EvidenceType = "rejected"
		}
		return out, nil
	}
	// P0-04: normalize honest evidence defaults so queue/steer never pretend executed.
	if out.State == "" {
		out.State = "accepted"
	}
	if out.EvidenceType == "" {
		switch action {
		case "queue":
			out.EvidenceType = "queued"
		default:
			out.EvidenceType = "agent_accepted"
		}
	}
	return out, nil
}
