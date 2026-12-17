package main

import (
	"context"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	whatsmeow "github.com/polymorfa/hypermeow"
	"github.com/polymorfa/hypermeow/types"
	"github.com/purpshell/meowcaller"
	"github.com/rs/zerolog"
)

const (
	callFrameBytes = meowcaller.FrameSamples * 2 // 960 * 2 = 1920 bytes (60 ms @ 16 kHz s16le mono)
	audioQueueCap  = 8                           // ~480 ms max buffer; drop oldest to keep latency bounded
)

// CallStateDTO is a flat JSON snapshot of the active (or recently ended) 1:1 voice call.
type CallStateDTO struct {
	Seq           int64  `json:"seq"`
	State         string `json:"state"`         // IDLE, CALLING, RINGING, CONNECTING, ACTIVE, ENDED
	CallID        string `json:"callId"`
	PeerJID       string `json:"peerJID"`
	PeerName      string `json:"peerName"`
	Direction     string `json:"direction"`     // OUTGOING, INCOMING, ""
	IsMuted       bool   `json:"isMuted"`
	IsRemoteMuted bool   `json:"isRemoteMuted"`
	IsVideo       bool   `json:"isVideo"`
	Error         string `json:"error"`
	EndReason     string `json:"endReason"`
	StartedAt     int64  `json:"startedAt"` // unix millis when ACTIVE
	AudioPort     int    `json:"audioPort"`
	SampleRate    int    `json:"sampleRate"`
	FrameSamples  int    `json:"frameSamples"`
}

type androidLogWriter struct{}

func (androidLogWriter) Write(p []byte) (int, error) {
	msg := strings.TrimSpace(string(p))
	if msg != "" {
		logi("meowcaller: %s", msg)
	}
	return len(p), nil
}

// liveMicSource adapts micCh into a non-blocking meowcaller.AudioSource.
// When no microphone frame is ready yet, it returns (nil, nil) so meowcaller
// transmits silence on its 60 ms cadence without stalling the send loop.
type liveMicSource struct {
	ch     <-chan []float32
	closed atomic.Bool
}

func newLiveMicSource(ch <-chan []float32) *liveMicSource {
	return &liveMicSource{ch: ch}
}

func (s *liveMicSource) ReadFrame() ([]float32, error) {
	if s.closed.Load() {
		return nil, io.EOF
	}
	select {
	case frame, ok := <-s.ch:
		if !ok {
			return nil, io.EOF
		}
		return frame, nil
	default:
		return nil, nil
	}
}

func (s *liveMicSource) Close() error {
	s.closed.Store(true)
	return nil
}

type callManager struct {
	bridge    *Bridge
	audioPort int

	mu         sync.Mutex
	seq        int64
	notifyCh   chan struct{}
	state      CallStateDTO
	activeCall *meowcaller.Call
	micSource  *liveMicSource
	hookErr    string

	micCh       chan []float32
	spkCh       chan []byte
	audioConnMu sync.Mutex
	audioConn   net.Conn
}

func newCallManager(bridge *Bridge, audioPort int) *callManager {
	cm := &callManager{
		bridge:    bridge,
		audioPort: audioPort,
		notifyCh:  make(chan struct{}),
		micCh:     make(chan []float32, audioQueueCap),
		spkCh:     make(chan []byte, audioQueueCap),
	}
	cm.state = cm.idleStateLocked()
	return cm
}

func (cm *callManager) idleStateLocked() CallStateDTO {
	return CallStateDTO{
		Seq:          cm.seq,
		State:        "IDLE",
		AudioPort:    cm.audioPort,
		SampleRate:   meowcaller.SampleRate,
		FrameSamples: meowcaller.FrameSamples,
	}
}

func (cm *callManager) bumpLocked() int64 {
	cm.seq++
	cm.state.Seq = cm.seq
	close(cm.notifyCh)
	cm.notifyCh = make(chan struct{})
	return cm.seq
}

func (cm *callManager) snapshot() CallStateDTO {
	cm.mu.Lock()
	defer cm.mu.Unlock()
	return cm.state
}

func (cm *callManager) waitForChange(ctx context.Context, since int64, timeout time.Duration) CallStateDTO {
	cm.mu.Lock()
	if cm.seq > since {
		st := cm.state
		cm.mu.Unlock()
		return st
	}
	ch := cm.notifyCh
	cm.mu.Unlock()

	timer := time.NewTimer(timeout)
	defer timer.Stop()

	select {
	case <-ch:
	case <-timer.C:
	case <-ctx.Done():
	}
	return cm.snapshot()
}

func (cm *callManager) initCaller(wa *whatsmeow.Client) *meowcaller.Client {
	logger := zerolog.New(androidLogWriter{}).Level(zerolog.InfoLevel)
	caller := meowcaller.NewClient(
		wa,
		meowcaller.WithLogger(logger),
		meowcaller.WithOfferGate(func(offer meowcaller.IncomingOffer) bool {
			if offer.Group {
				logi("ignoring group call offer %s from %s", offer.CallID, offer.From.String())
				return false
			}
			return true
		}),
	)
	cm.mu.Lock()
	if err := caller.HookError(); err != nil {
		cm.hookErr = err.Error()
		logi("meowcaller hook error: %v", err)
	} else {
		cm.hookErr = ""
		logi("meowcaller initialized cleanly")
	}
	cm.mu.Unlock()

	caller.OnIncomingCall(cm.onIncomingCall)
	return caller
}

func (cm *callManager) resolvePeerName(peer types.JID) string {
	jidStr := peer.ToNonAD().String()
	cm.bridge.mu.RLock()
	defer cm.bridge.mu.RUnlock()

	if name := strings.TrimSpace(cm.bridge.names[jidStr]); name != "" {
		return name
	}
	if chat, ok := cm.bridge.chats[jidStr]; ok && strings.TrimSpace(chat.Name) != "" {
		return chat.Name
	}
	// Check LID <-> PN pairing map in both directions
	if paired, ok := cm.bridge.jidPairs[jidStr]; ok {
		if name := strings.TrimSpace(cm.bridge.names[paired]); name != "" {
			return name
		}
		if chat, ok := cm.bridge.chats[paired]; ok && strings.TrimSpace(chat.Name) != "" {
			return chat.Name
		}
	}
	for k, v := range cm.bridge.jidPairs {
		if v == jidStr {
			if name := strings.TrimSpace(cm.bridge.names[k]); name != "" {
				return name
			}
			if chat, ok := cm.bridge.chats[k]; ok && strings.TrimSpace(chat.Name) != "" {
				return chat.Name
			}
		}
	}
	return shortUser(jidStr)
}

func (cm *callManager) drainAudioQueues() {
	for {
		select {
		case <-cm.micCh:
		default:
			goto drainSpk
		}
	}
drainSpk:
	for {
		select {
		case <-cm.spkCh:
		default:
			return
		}
	}
}

func (cm *callManager) pushMicFrame(frame []float32) {
	select {
	case cm.micCh <- frame:
	default:
		select {
		case <-cm.micCh:
		default:
		}
		select {
		case cm.micCh <- frame:
		default:
		}
	}
}

func (cm *callManager) pushSpkBytes(pcm []byte) {
	select {
	case cm.spkCh <- pcm:
	default:
		select {
		case <-cm.spkCh:
		default:
		}
		select {
		case cm.spkCh <- pcm:
		default:
		}
	}
}

func (cm *callManager) closeAudioConn() {
	cm.audioConnMu.Lock()
	conn := cm.audioConn
	cm.audioConn = nil
	cm.audioConnMu.Unlock()
	if conn != nil {
		_ = conn.Close()
	}
}

func (cm *callManager) startAudioServer() {
	addr := fmt.Sprintf("127.0.0.1:%d", cm.audioPort)
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		logi("audio server listen error on %s: %v", addr, err)
		return
	}
	logi("audio server listening on %s", addr)
	for {
		conn, err := ln.Accept()
		if err != nil {
			logi("audio server accept error: %v", err)
			return
		}
		if tc, ok := conn.(*net.TCPConn); ok {
			_ = tc.SetNoDelay(true)
		}
		cm.handleAudioConn(conn)
	}
}

func (cm *callManager) handleAudioConn(conn net.Conn) {
	cm.audioConnMu.Lock()
	old := cm.audioConn
	cm.audioConn = conn
	cm.audioConnMu.Unlock()
	if old != nil {
		_ = old.Close()
	}

	cm.drainAudioQueues()
	done := make(chan struct{})

	// Speaker writer: Go (decoded MLow) -> Android AudioTrack (s16le)
	go func() {
		defer close(done)
		for pcm := range cm.spkCh {
			if _, err := conn.Write(pcm); err != nil {
				_ = conn.Close()
				return
			}
			cm.audioConnMu.Lock()
			stillActive := cm.audioConn == conn
			cm.audioConnMu.Unlock()
			if !stillActive {
				return
			}
		}
	}()

	// Mic reader: Android AudioRecord (s16le) -> Go (meowcaller AudioSource)
	go func() {
		buf := make([]byte, callFrameBytes)
		defer func() {
			_ = conn.Close()
			cm.audioConnMu.Lock()
			if cm.audioConn == conn {
				cm.audioConn = nil
			}
			cm.audioConnMu.Unlock()
		}()
		for {
			if _, err := io.ReadFull(conn, buf); err != nil {
				return
			}
			frame := make([]float32, meowcaller.FrameSamples)
			for i := 0; i < meowcaller.FrameSamples; i++ {
				sample := int16(binary.LittleEndian.Uint16(buf[2*i:]))
				frame[i] = float32(sample) / 32768.0
			}
			cm.pushMicFrame(frame)
		}
	}()

	_ = done
}

func (cm *callManager) attachCallLocked(call *meowcaller.Call) {
	if cm.micSource != nil {
		_ = cm.micSource.Close()
	}
	cm.drainAudioQueues()
	src := newLiveMicSource(cm.micCh)
	cm.micSource = src
	cm.activeCall = call

	call.Receive(meowcaller.SinkFunc(func(frame []float32) {
		if len(frame) == 0 {
			return
		}
		out := make([]byte, len(frame)*2)
		for i, s := range frame {
			v := s * 32768.0
			if v > 32767 {
				v = 32767
			} else if v < -32768 {
				v = -32768
			}
			binary.LittleEndian.PutUint16(out[2*i:], uint16(int16(v)))
		}
		cm.pushSpkBytes(out)
	}))
	call.Play(src)

	callID := call.ID()
	call.OnStateChange(func(phase meowcaller.CallPhase) {
		cm.onCallPhaseChanged(callID, phase)
	})
	call.OnPeerAccept(func() {
		cm.mu.Lock()
		defer cm.mu.Unlock()
		if cm.state.CallID != callID {
			return
		}
		if cm.state.State == "CALLING" || cm.state.State == "RINGING" {
			cm.state.State = "CONNECTING"
			cm.bumpLocked()
		}
	})
	call.OnReady(func() {
		cm.mu.Lock()
		defer cm.mu.Unlock()
		if cm.state.CallID != callID {
			return
		}
		cm.state.State = "ACTIVE"
		if cm.state.StartedAt == 0 {
			cm.state.StartedAt = time.Now().UnixMilli()
		}
		cm.bumpLocked()
	})
	call.OnMuteState(func(muted bool) {
		cm.mu.Lock()
		defer cm.mu.Unlock()
		if cm.state.CallID != callID {
			return
		}
		cm.state.IsRemoteMuted = muted
		cm.bumpLocked()
	})
	call.OnEnd(func(reason string) {
		cm.finishCall(callID, reason, "")
	})
}

func (cm *callManager) onIncomingCall(call *meowcaller.Call) {
	peer := call.Peer()
	peerName := cm.resolvePeerName(peer)

	cm.mu.Lock()
	if cm.activeCall != nil && cm.state.State != "IDLE" && cm.state.State != "ENDED" {
		cm.mu.Unlock()
		logi("rejecting overlapping incoming call %s", call.ID())
		_ = call.Reject()
		return
	}
	cm.state = CallStateDTO{
		State:        "RINGING",
		CallID:       call.ID(),
		PeerJID:      peer.ToNonAD().String(),
		PeerName:     peerName,
		Direction:    "INCOMING",
		IsVideo:      call.IsVideo(),
		AudioPort:    cm.audioPort,
		SampleRate:   meowcaller.SampleRate,
		FrameSamples: meowcaller.FrameSamples,
	}
	cm.attachCallLocked(call)
	cm.bumpLocked()
	cm.mu.Unlock()
	logi("incoming call %s from %s (%s)", call.ID(), peerName, peer.String())
}

func (cm *callManager) onCallPhaseChanged(callID string, phase meowcaller.CallPhase) {
	mapped := callPhaseToString(phase)
	cm.mu.Lock()
	defer cm.mu.Unlock()
	if cm.state.CallID != callID {
		return
	}
	if cm.state.State == "ENDED" || mapped == "IDLE" {
		return
	}
	cm.state.State = mapped
	if mapped == "ACTIVE" && cm.state.StartedAt == 0 {
		cm.state.StartedAt = time.Now().UnixMilli()
	}
	cm.bumpLocked()
}

func (cm *callManager) finishCall(callID, reason, errMsg string) {
	cm.mu.Lock()
	if callID != "" && cm.state.CallID != callID {
		cm.mu.Unlock()
		return
	}
	if cm.state.State == "IDLE" {
		cm.mu.Unlock()
		return
	}
	if cm.micSource != nil {
		_ = cm.micSource.Close()
		cm.micSource = nil
	}
	cm.activeCall = nil
	cm.state.State = "ENDED"
	if reason != "" {
		cm.state.EndReason = reason
	}
	if errMsg != "" {
		cm.state.Error = errMsg
	}
	endSeq := cm.bumpLocked()
	cm.mu.Unlock()

	cm.closeAudioConn()
	cm.drainAudioQueues()

	go func() {
		time.Sleep(3 * time.Second)
		cm.mu.Lock()
		defer cm.mu.Unlock()
		if cm.seq == endSeq && cm.state.State == "ENDED" {
			cm.state = cm.idleStateLocked()
			cm.bumpLocked()
		}
	}()
}

func (cm *callManager) abortActive(reason string) {
	cm.mu.Lock()
	call := cm.activeCall
	callID := cm.state.CallID
	cm.mu.Unlock()
	if call != nil {
		_ = call.Hangup()
	}
	if callID != "" {
		cm.finishCall(callID, reason, "")
	}
}

func (cm *callManager) startCall(chatID, peerName string) error {
	chatID = strings.TrimSpace(chatID)
	if chatID == "" {
		return fmt.Errorf("missing chatId")
	}
	if strings.HasSuffix(chatID, "@"+types.GroupServer) {
		return fmt.Errorf("group calls are not supported")
	}

	cm.bridge.mu.RLock()
	client := cm.bridge.client
	caller := cm.bridge.caller
	cm.bridge.mu.RUnlock()

	if client == nil || !client.IsConnected() {
		return fmt.Errorf("not connected to WhatsApp")
	}
	if caller == nil {
		return fmt.Errorf("call engine not ready")
	}

	if parsed, err := types.ParseJID(chatID); err == nil {
		if strings.TrimSpace(peerName) == "" {
			peerName = cm.resolvePeerName(parsed)
		}
	} else if strings.TrimSpace(peerName) == "" {
		peerName = chatID
	}

	cm.mu.Lock()
	if cm.hookErr != "" {
		errText := cm.hookErr
		cm.mu.Unlock()
		return fmt.Errorf("call hook error: %s", errText)
	}
	if cm.activeCall != nil && cm.state.State != "IDLE" && cm.state.State != "ENDED" {
		cm.mu.Unlock()
		return fmt.Errorf("another call is already in progress")
	}
	cm.state = CallStateDTO{
		State:        "CALLING",
		CallID:       "pending",
		PeerJID:      chatID,
		PeerName:     peerName,
		Direction:    "OUTGOING",
		AudioPort:    cm.audioPort,
		SampleRate:   meowcaller.SampleRate,
		FrameSamples: meowcaller.FrameSamples,
	}
	cm.bumpLocked()
	cm.mu.Unlock()

	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()

	call, err := caller.Call(ctx, chatID)
	if err != nil {
		logi("startCall(%s) failed: %v", chatID, err)
		cm.finishCall("pending", "failed", err.Error())
		return err
	}

	cm.mu.Lock()
	if cm.state.CallID != "pending" {
		// User cancelled while dialing
		cm.mu.Unlock()
		_ = call.Hangup()
		return nil
	}
	cm.state.CallID = call.ID()
	if !call.Peer().IsEmpty() {
		cm.state.PeerJID = call.Peer().ToNonAD().String()
	}
	cm.attachCallLocked(call)
	cm.bumpLocked()
	cm.mu.Unlock()
	logi("outgoing call %s started to %s", call.ID(), chatID)
	return nil
}

func (cm *callManager) answerCall() error {
	cm.mu.Lock()
	call := cm.activeCall
	if call == nil || cm.state.State != "RINGING" {
		cm.mu.Unlock()
		return fmt.Errorf("no ringing call to answer")
	}
	cm.state.State = "CONNECTING"
	cm.bumpLocked()
	cm.mu.Unlock()

	if err := call.Answer(); err != nil {
		cm.finishCall(call.ID(), "failed", err.Error())
		return err
	}
	return nil
}

func (cm *callManager) rejectCall() error {
	cm.mu.Lock()
	call := cm.activeCall
	callID := cm.state.CallID
	cm.mu.Unlock()
	if call == nil {
		return fmt.Errorf("no active call to reject")
	}
	err := call.Reject()
	cm.finishCall(callID, "rejected", "")
	return err
}

func (cm *callManager) hangupCall() error {
	cm.mu.Lock()
	call := cm.activeCall
	callID := cm.state.CallID
	cm.mu.Unlock()
	if call == nil {
		if callID != "" {
			cm.finishCall(callID, "cancelled", "")
		}
		return nil
	}
	err := call.Hangup()
	cm.finishCall(callID, "hangup", "")
	return err
}

func (cm *callManager) setMuted(muted bool) error {
	cm.mu.Lock()
	call := cm.activeCall
	if call == nil {
		cm.mu.Unlock()
		return fmt.Errorf("no active call")
	}
	cm.state.IsMuted = muted
	cm.bumpLocked()
	cm.mu.Unlock()
	return call.SetMuted(muted)
}

func (cm *callManager) dismissEnded() {
	cm.mu.Lock()
	defer cm.mu.Unlock()
	if cm.state.State == "ENDED" {
		cm.state = cm.idleStateLocked()
		cm.bumpLocked()
	}
}

func (cm *callManager) registerRoutes(mux *http.ServeMux) {
	mux.HandleFunc("/call/state", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, cm.snapshot())
	})

	mux.HandleFunc("/call/events", func(w http.ResponseWriter, r *http.Request) {
		since, _ := strconv.ParseInt(r.URL.Query().Get("since"), 10, 64)
		timeoutSec := 25
		if tStr := r.URL.Query().Get("timeout"); tStr != "" {
			if v, err := strconv.Atoi(tStr); err == nil && v >= 1 && v <= 60 {
				timeoutSec = v
			}
		}
		st := cm.waitForChange(r.Context(), since, time.Duration(timeoutSec)*time.Second)
		writeJSON(w, st)
	})

	mux.HandleFunc("/call/start", func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			ChatID   string `json:"chatId"`
			PeerName string `json:"peerName"`
		}
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			writeJSON(w, map[string]interface{}{"ok": false, "error": err.Error()})
			return
		}
		if err := cm.startCall(req.ChatID, req.PeerName); err != nil {
			writeJSON(w, map[string]interface{}{"ok": false, "error": err.Error()})
			return
		}
		writeJSON(w, map[string]interface{}{"ok": true})
	})

	mux.HandleFunc("/call/answer", func(w http.ResponseWriter, r *http.Request) {
		if err := cm.answerCall(); err != nil {
			writeJSON(w, map[string]interface{}{"ok": false, "error": err.Error()})
			return
		}
		writeJSON(w, map[string]interface{}{"ok": true})
	})

	mux.HandleFunc("/call/reject", func(w http.ResponseWriter, r *http.Request) {
		if err := cm.rejectCall(); err != nil {
			writeJSON(w, map[string]interface{}{"ok": false, "error": err.Error()})
			return
		}
		writeJSON(w, map[string]interface{}{"ok": true})
	})

	mux.HandleFunc("/call/hangup", func(w http.ResponseWriter, r *http.Request) {
		if err := cm.hangupCall(); err != nil {
			writeJSON(w, map[string]interface{}{"ok": false, "error": err.Error()})
			return
		}
		writeJSON(w, map[string]interface{}{"ok": true})
	})

	mux.HandleFunc("/call/mute", func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			Muted bool `json:"muted"`
		}
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			writeJSON(w, map[string]interface{}{"ok": false, "error": err.Error()})
			return
		}
		if err := cm.setMuted(req.Muted); err != nil {
			writeJSON(w, map[string]interface{}{"ok": false, "error": err.Error()})
			return
		}
		writeJSON(w, map[string]interface{}{"ok": true})
	})

	mux.HandleFunc("/call/dismiss", func(w http.ResponseWriter, r *http.Request) {
		cm.dismissEnded()
		writeJSON(w, map[string]interface{}{"ok": true})
	})
}

func callPhaseToString(p meowcaller.CallPhase) string {
	switch p {
	case meowcaller.CallPhaseIdle:
		return "IDLE"
	case meowcaller.CallPhaseCalling:
		return "CALLING"
	case meowcaller.CallPhaseRinging:
		return "RINGING"
	case meowcaller.CallPhaseConnecting:
		return "CONNECTING"
	case meowcaller.CallPhaseActive:
		return "ACTIVE"
	case meowcaller.CallPhaseEnded:
		return "ENDED"
	default:
		return "CONNECTING"
	}
}
