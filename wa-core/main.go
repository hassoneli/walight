package main

/*
#cgo LDFLAGS: -llog
#include <stdlib.h>
#include <android/log.h>
static void waLogAndroid(const char* msg) {
    __android_log_write(ANDROID_LOG_INFO, "WaCore", msg);
}
*/
import "C"

import (
	"context"
	"database/sql"
	"encoding/json"
	"fmt"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode"
	"unsafe"

	_ "github.com/mattn/go-sqlite3"
	whatsmeow "github.com/polymorfa/hypermeow"
	"github.com/polymorfa/hypermeow/appstate"
	"github.com/polymorfa/hypermeow/proto/waE2E"
	"github.com/polymorfa/hypermeow/store"
	"github.com/polymorfa/hypermeow/store/sqlstore"
	"github.com/polymorfa/hypermeow/types"
	"github.com/polymorfa/hypermeow/types/events"
	waLog "github.com/polymorfa/hypermeow/util/log"
	"github.com/purpshell/meowcaller"
	"google.golang.org/protobuf/proto"
)

type ChatDTO struct {
	ID          string `json:"id"`
	Name        string `json:"name"`
	LastMessage string `json:"lastMessage"`
	Time        string `json:"time"`
	UnreadCount int    `json:"unreadCount"`
	IsMuted     bool   `json:"isMuted"`
	Timestamp   int64  `json:"-"`
}

type MessageDTO struct {
	ID           string `json:"id"`
	Sender       string `json:"sender"`
	Text         string `json:"text"`
	Time         string `json:"time"`
	IsOutgoing   bool   `json:"isOutgoing"`
	HasImage     bool   `json:"hasImage,omitempty"`
	HasAudio     bool   `json:"hasAudio,omitempty"`
	AudioSeconds int    `json:"audioSeconds,omitempty"`
	Timestamp    int64  `json:"-"`
}

type StateDTO struct {
	State         string `json:"state"`
	Detail        string `json:"detail"`
	QrCode        string `json:"qrCode"`
	PairingCode   string `json:"pairingCode"`
	ArchivedCount int    `json:"archivedCount"`
}

type Bridge struct {
	mu          sync.RWMutex
	dataDir     string
	state       string
	detail      string
	qrCode      string
	pairingCode string

	cacheDB   *sql.DB
	dbWriteCh chan func()
	container *sqlstore.Container
	client    *whatsmeow.Client
	caller    *meowcaller.Client
	callMgr   *callManager
	cancelCtx context.CancelFunc

	chats     map[string]*ChatDTO
	messages  map[string][]*MessageDTO
	media     map[string]*MediaRecord
	mediaGate *mediaDownloadGate
	names     map[string]string
	archived  map[string]bool
	jidPairs  map[string]string
}

var (
	globalBridge *Bridge
	startOnce    sync.Once
)

func logi(format string, args ...interface{}) {
	msg := fmt.Sprintf(format, args...)
	cmsg := C.CString(msg)
	C.waLogAndroid(cmsg)
	C.free(unsafe.Pointer(cmsg))
}

func newBridge(dataDir string, audioPort int) *Bridge {
	// Identify as WaLight in WhatsApp → Linked Devices and request full history sync
	store.SetOSInfo("WaLight (Wear OS)", [3]uint32{1, 0, 2})
	store.SetWAVersion(store.WAVersionContainer{2, 3000, 1054751086})
	store.DeviceProps.RequireFullSync = proto.Bool(true)

	b := &Bridge{
		dataDir:   dataDir,
		state:     "LOADING",
		detail:    "Connecting to WhatsApp…",
		chats:     make(map[string]*ChatDTO),
		messages:  make(map[string][]*MessageDTO),
		media:     make(map[string]*MediaRecord),
		mediaGate: newMediaDownloadGate(),
		names:     make(map[string]string),
		archived:  make(map[string]bool),
		jidPairs:  make(map[string]string),
	}
	b.callMgr = newCallManager(b, audioPort)
	b.initCacheDB()
	return b
}

func (b *Bridge) dbPath() string {
	return filepath.Join(b.dataDir, "whatsmeow.db")
}

func (b *Bridge) cacheDBPath() string {
	return filepath.Join(b.dataDir, "walight_cache.db")
}

func (b *Bridge) initCacheDB() {
	_ = os.MkdirAll(b.dataDir, 0o700)
	dsn := fmt.Sprintf("file:%s?_busy_timeout=5000", b.cacheDBPath())
	db, err := sql.Open("sqlite3", dsn)
	if err != nil {
		return
	}
	_, _ = db.Exec(`
		CREATE TABLE IF NOT EXISTS chats (
			id TEXT PRIMARY KEY,
			name TEXT NOT NULL,
			last_message TEXT NOT NULL,
			time_str TEXT NOT NULL,
			unread_count INTEGER NOT NULL,
			is_muted INTEGER NOT NULL,
			ts INTEGER NOT NULL
		);
		CREATE TABLE IF NOT EXISTS messages (
			id TEXT NOT NULL,
			chat_id TEXT NOT NULL,
			sender TEXT NOT NULL,
			text TEXT NOT NULL,
			time_str TEXT NOT NULL,
			is_outgoing INTEGER NOT NULL,
			ts INTEGER NOT NULL,
			has_image INTEGER NOT NULL DEFAULT 0,
			has_audio INTEGER NOT NULL DEFAULT 0,
			audio_seconds INTEGER NOT NULL DEFAULT 0,
			PRIMARY KEY (chat_id, id)
		);
		CREATE TABLE IF NOT EXISTS message_media (
			chat_id TEXT NOT NULL,
			msg_id TEXT NOT NULL,
			media_kind TEXT NOT NULL DEFAULT 'image',
			mime_type TEXT NOT NULL DEFAULT 'image/jpeg',
			thumb_bytes BLOB,
			proto_bytes BLOB,
			file_path TEXT NOT NULL DEFAULT '',
			PRIMARY KEY (chat_id, msg_id)
		);
		CREATE TABLE IF NOT EXISTS archived_chats (
			id TEXT PRIMARY KEY
		);
		CREATE INDEX IF NOT EXISTS idx_messages_chat_ts ON messages(chat_id, ts);
	`)
	// Idempotent schema upgrades for existing installs upgrading from <= 1.0.6
	_, _ = db.Exec(`ALTER TABLE messages ADD COLUMN has_image INTEGER NOT NULL DEFAULT 0`)
	_, _ = db.Exec(`ALTER TABLE messages ADD COLUMN has_audio INTEGER NOT NULL DEFAULT 0`)
	_, _ = db.Exec(`ALTER TABLE messages ADD COLUMN audio_seconds INTEGER NOT NULL DEFAULT 0`)
	_, _ = db.Exec(`ALTER TABLE message_media ADD COLUMN media_kind TEXT NOT NULL DEFAULT 'image'`)
	b.cacheDB = db
	b.cacheDB.SetMaxOpenConns(1)
	b.dbWriteCh = make(chan func(), 4096)
	go func() {
		for fn := range b.dbWriteCh {
			fn()
		}
	}()
	b.loadFromCacheDB()
}

func (b *Bridge) enqueueDBWrite(fn func()) {
	if b.cacheDB == nil || b.dbWriteCh == nil {
		return
	}
	select {
	case b.dbWriteCh <- fn:
	default:
		// Drop if queue is full rather than spawning unbounded cgo threads
	}
}

func (b *Bridge) loadFromCacheDB() {
	if b.cacheDB == nil {
		return
	}
	b.mu.Lock()
	defer b.mu.Unlock()

	aRows, err := b.cacheDB.Query(`SELECT id FROM archived_chats`)
	if err == nil {
		defer aRows.Close()
		for aRows.Next() {
			var id string
			if err := aRows.Scan(&id); err == nil && id != "" {
				b.archived[id] = true
			}
		}
	}

	_, _ = b.cacheDB.Exec(`DELETE FROM chats WHERE ts <= 1 AND last_message = ''`)

	rows, err := b.cacheDB.Query(`SELECT id, name, last_message, time_str, unread_count, is_muted, ts FROM chats`)
	if err == nil {
		defer rows.Close()
		for rows.Next() {
			var c ChatDTO
			var muted int
			if err := rows.Scan(&c.ID, &c.Name, &c.LastMessage, &c.Time, &c.UnreadCount, &muted, &c.Timestamp); err == nil {
				if c.Name != "" {
					b.names[c.ID] = c.Name
				}
				if c.Timestamp <= 1 && c.LastMessage == "" {
					continue
				}
				c.IsMuted = muted != 0
				copyC := c
				b.chats[c.ID] = &copyC
			}
		}
	}

	mediaRows, err := b.cacheDB.Query(`SELECT chat_id, msg_id, media_kind, mime_type, thumb_bytes, proto_bytes, file_path FROM message_media`)
	if err == nil {
		defer mediaRows.Close()
		for mediaRows.Next() {
			var rec MediaRecord
			if err := mediaRows.Scan(&rec.ChatID, &rec.MsgID, &rec.Kind, &rec.MimeType, &rec.ThumbBytes, &rec.ProtoBytes, &rec.FilePath); err == nil {
				if rec.Kind == "" {
					if strings.HasPrefix(strings.ToLower(rec.MimeType), "audio/") {
						rec.Kind = mediaKindAudio
					} else {
						rec.Kind = mediaKindImage
					}
				}
				copyRec := rec
				b.media[mediaKey(rec.ChatID, rec.MsgID)] = &copyRec
			}
		}
	}

	mRows, err := b.cacheDB.Query(`SELECT id, chat_id, sender, text, time_str, is_outgoing, ts, has_image, has_audio, audio_seconds FROM messages ORDER BY ts ASC`)
	if err == nil {
		defer mRows.Close()
		for mRows.Next() {
			var m MessageDTO
			var chatID string
			var out int
			var hasImg int
			var hasAud int
			if err := mRows.Scan(&m.ID, &chatID, &m.Sender, &m.Text, &m.Time, &out, &m.Timestamp, &hasImg, &hasAud, &m.AudioSeconds); err == nil {
				m.IsOutgoing = out != 0
				rec := b.media[mediaKey(chatID, m.ID)]
				m.HasImage = hasImg != 0 || (rec != nil && rec.Kind == mediaKindImage)
				m.HasAudio = hasAud != 0 || (rec != nil && rec.Kind == mediaKindAudio)
				copyM := m
				b.messages[chatID] = append(b.messages[chatID], &copyM)
			}
		}
	}
}

func (b *Bridge) saveChatAsync(c ChatDTO) {
	if b.cacheDB == nil {
		return
	}
	muted := 0
	if c.IsMuted {
		muted = 1
	}
	b.enqueueDBWrite(func() {
		_, _ = b.cacheDB.Exec(
			`INSERT INTO chats (id, name, last_message, time_str, unread_count, is_muted, ts)
			 VALUES (?, ?, ?, ?, ?, ?, ?)
			 ON CONFLICT(id) DO UPDATE SET
			   name=excluded.name,
			   last_message=CASE WHEN excluded.last_message != '' THEN excluded.last_message ELSE chats.last_message END,
			   time_str=CASE WHEN excluded.time_str != '' THEN excluded.time_str ELSE chats.time_str END,
			   unread_count=excluded.unread_count,
			   is_muted=excluded.is_muted,
			   ts=CASE WHEN excluded.ts > chats.ts THEN excluded.ts ELSE chats.ts END`,
			c.ID, c.Name, c.LastMessage, c.Time, c.UnreadCount, muted, c.Timestamp,
		)
	})
}

func (b *Bridge) saveMessageAsync(chatID string, m MessageDTO) {
	if b.cacheDB == nil || m.ID == "" {
		return
	}
	out := 0
	if m.IsOutgoing {
		out = 1
	}
	hasImg := 0
	if m.HasImage {
		hasImg = 1
	}
	hasAud := 0
	if m.HasAudio {
		hasAud = 1
	}
	b.enqueueDBWrite(func() {
		_, _ = b.cacheDB.Exec(
			`INSERT INTO messages (id, chat_id, sender, text, time_str, is_outgoing, ts, has_image, has_audio, audio_seconds)
			 VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
			 ON CONFLICT(chat_id, id) DO UPDATE SET
			   has_image = CASE WHEN excluded.has_image != 0 THEN 1 ELSE messages.has_image END,
			   has_audio = CASE WHEN excluded.has_audio != 0 THEN 1 ELSE messages.has_audio END,
			   audio_seconds = CASE WHEN excluded.audio_seconds > 0 THEN excluded.audio_seconds ELSE messages.audio_seconds END`,
			m.ID, chatID, m.Sender, m.Text, m.Time, out, m.Timestamp, hasImg, hasAud, m.AudioSeconds,
		)
	})
}

func (b *Bridge) setState(state, detail string) {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.state = state
	b.detail = detail
	if state == "READY" {
		b.qrCode = ""
		b.pairingCode = ""
	}
}

func (b *Bridge) initClient() {
	b.mu.Lock()
	if b.callMgr != nil {
		go b.callMgr.abortActive("reconnecting")
	}
	if b.cancelCtx != nil {
		b.cancelCtx()
	}
	if b.client != nil {
		b.client.Disconnect()
		b.client = nil
		b.caller = nil
	}
	if b.container != nil {
		_ = b.container.Close()
		b.container = nil
	}
	ctx, cancel := context.WithCancel(context.Background())
	b.cancelCtx = cancel
	b.state = "LOADING"
	b.detail = "Initializing WhatsApp…"
	b.qrCode = ""
	b.pairingCode = ""
	b.mu.Unlock()

	if err := os.MkdirAll(b.dataDir, 0o700); err != nil {
		b.setState("ERROR", "Storage error: "+err.Error())
		return
	}

	dsn := fmt.Sprintf("file:%s?_foreign_keys=on&_busy_timeout=5000", b.dbPath())
	logger := waLog.Noop

	container, err := sqlstore.New(ctx, "sqlite3", dsn, logger)
	if err != nil {
		b.setState("ERROR", "DB error: "+err.Error())
		return
	}

	deviceStore, err := container.GetFirstDevice(ctx)
	if err != nil {
		b.setState("ERROR", "Device store error: "+err.Error())
		return
	}

	client := whatsmeow.NewClient(deviceStore, logger)
	client.EmitAppStateEventsOnFullSync = true
	client.AddEventHandler(b.handleEvent)

	caller := b.callMgr.initCaller(client)

	b.mu.Lock()
	b.container = container
	b.client = client
	b.caller = caller
	b.mu.Unlock()

	b.syncArchivedFromStore()

	if client.Store.ID == nil {
		qrChan, err := client.GetQRChannel(ctx)
		if err != nil {
			b.setState("ERROR", "QR init error: "+err.Error())
			return
		}
		if err := client.Connect(); err != nil {
			b.setState("ERROR", "Connect error: "+err.Error())
			return
		}
		go b.watchQR(ctx, qrChan)
	} else {
		b.setState("LOADING", "Reconnecting session…")
		if err := client.Connect(); err != nil {
			b.setState("ERROR", "Reconnect error: "+err.Error())
			return
		}
	}
}

func (b *Bridge) watchQR(ctx context.Context, qrChan <-chan whatsmeow.QRChannelItem) {
	for evt := range qrChan {
		select {
		case <-ctx.Done():
			return
		default:
		}
		switch evt.Event {
		case "code":
			b.mu.Lock()
			if b.state != "PAIRING_CODE" {
				b.state = "NEED_QR"
				b.detail = "Scan QR code with WhatsApp"
			}
			b.qrCode = evt.Code
			b.mu.Unlock()
		case "success":
			b.setState("READY", "Connected")
			return
		case "timeout":
			b.setState("LOADING", "QR expired, refreshing…")
			go func() {
				time.Sleep(1 * time.Second)
				b.initClient()
			}()
			return
		}
	}
}

func (b *Bridge) handleEvent(rawEvt interface{}) {
	switch evt := rawEvt.(type) {
	case *events.Connected:
		b.mu.RLock()
		loggedIn := b.client != nil && b.client.Store.ID != nil
		b.mu.RUnlock()
		if loggedIn {
			b.setState("READY", "Connected")
			go b.syncDirectory(false)
		}

	case *events.PairSuccess:
		b.setState("READY", "Linked!")
		go b.syncDirectory(false)

	case *events.OfflineSyncCompleted:
		go func() {
			_ = b.fetchArchiveAppState(false)
			b.syncArchivedFromStore()
		}()

	case *events.LoggedOut:
		b.resetSession()

	case *events.PushName:
		if evt.NewPushName != "" {
			b.mu.Lock()
			jidStr := evt.JID.ToNonAD().String()
			b.names[jidStr] = evt.NewPushName
			if chat, ok := b.chats[jidStr]; ok && (chat.Name == "" || chat.Name == evt.JID.User) {
				chat.Name = evt.NewPushName
				b.saveChatAsync(*chat)
			}
			b.mu.Unlock()
		}

	case *events.Archive:
		jidStr := evt.JID.ToNonAD().String()
		if jidStr != "" {
			isArch := evt.Action != nil && evt.Action.GetArchived()
			logi("events.Archive jid=%s archived=%v fullSync=%v", jidStr, isArch, evt.FromFullSync)
			b.setArchived(jidStr, isArch)
		}

	case *events.AppStateSyncComplete:
		if evt.Name == appstate.WAPatchRegularLow {
			go b.syncArchivedFromStore()
		}

	case *events.HistorySync:
		b.ingestHistorySync(evt)

	case *events.Message:
		b.ingestMessage(evt)
	}
}

func normalizeJIDStr(raw string) string {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return ""
	}
	if jid, err := types.ParseJID(raw); err == nil && !jid.IsEmpty() {
		return jid.ToNonAD().String()
	}
	return raw
}

func (b *Bridge) recordJIDPairLocked(a, c string) {
	na := normalizeJIDStr(a)
	nc := normalizeJIDStr(c)
	if na == "" || nc == "" || na == nc {
		return
	}
	b.jidPairs[na] = nc
	b.jidPairs[nc] = na
}

func (b *Bridge) isChatArchivedFastLocked(id string) bool {
	if b.archived[id] {
		return true
	}
	if pair, ok := b.jidPairs[id]; ok && b.archived[pair] {
		return true
	}
	return false
}

func (b *Bridge) jidAliasesLocked(client *whatsmeow.Client, rawJIDs ...string) []string {
	seen := make(map[string]struct{}, len(rawJIDs)*3)
	out := make([]string, 0, len(rawJIDs)*3)
	add := func(s string) {
		if s == "" {
			return
		}
		if _, ok := seen[s]; !ok {
			seen[s] = struct{}{}
			out = append(out, s)
		}
	}
	for _, raw := range rawJIDs {
		norm := normalizeJIDStr(raw)
		if norm == "" {
			continue
		}
		add(norm)
		if pair, ok := b.jidPairs[norm]; ok {
			add(pair)
		}
		if client != nil && client.Store != nil {
			if parsed, err := types.ParseJID(norm); err == nil && !parsed.IsEmpty() {
				if alt, err := client.Store.GetAltJID(context.Background(), parsed); err == nil && !alt.IsEmpty() {
					altStr := alt.ToNonAD().String()
					add(altStr)
					if pair, ok := b.jidPairs[altStr]; ok {
						add(pair)
					}
				}
			}
		}
	}
	return out
}

func (b *Bridge) markArchivedLocked(aliases []string, archived bool) {
	if len(aliases) == 0 {
		return
	}
	var changed []string
	for _, id := range aliases {
		if archived {
			if !b.archived[id] {
				b.archived[id] = true
				changed = append(changed, id)
			}
		} else {
			if b.archived[id] {
				delete(b.archived, id)
				changed = append(changed, id)
			}
		}
	}
	if len(changed) > 0 && b.cacheDB != nil {
		b.enqueueDBWrite(func() {
			for _, id := range changed {
				if archived {
					_, _ = b.cacheDB.Exec(`INSERT OR IGNORE INTO archived_chats (id) VALUES (?)`, id)
				} else {
					_, _ = b.cacheDB.Exec(`DELETE FROM archived_chats WHERE id = ?`, id)
				}
			}
		})
	}
}

func (b *Bridge) setArchived(jidStr string, archived bool) {
	b.mu.Lock()
	client := b.client
	aliases := b.jidAliasesLocked(client, jidStr)
	b.markArchivedLocked(aliases, archived)
	b.mu.Unlock()
}

func (b *Bridge) isArchivedInStore(client *whatsmeow.Client, aliases []string) bool {
	if client == nil || client.Store == nil || client.Store.ChatSettings == nil {
		return false
	}
	for _, id := range aliases {
		jid, err := types.ParseJID(id)
		if err != nil || jid.IsEmpty() {
			continue
		}
		settings, err := client.Store.ChatSettings.GetChatSettings(context.Background(), jid)
		if err == nil && settings.Found && settings.Archived {
			return true
		}
	}
	return false
}

func (b *Bridge) isArchivedLocked(client *whatsmeow.Client, aliases []string) bool {
	for _, id := range aliases {
		if b.isChatArchivedFastLocked(id) {
			b.markArchivedLocked(aliases, true)
			return true
		}
	}
	if b.isArchivedInStore(client, aliases) {
		b.markArchivedLocked(aliases, true)
		return true
	}
	return false
}

func (b *Bridge) fetchArchiveAppState(fullSync bool) error {
	b.mu.RLock()
	client := b.client
	b.mu.RUnlock()
	if client == nil || !client.IsConnected() || client.Store == nil || client.Store.ID == nil {
		return fmt.Errorf("not connected")
	}
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	err := client.FetchAppState(ctx, appstate.WAPatchRegularLow, fullSync, false)
	if err != nil {
		logi("FetchAppState(regular_low, full=%v) error: %v", fullSync, err)
	} else {
		logi("FetchAppState(regular_low, full=%v) ok", fullSync)
		b.syncArchivedFromStore()
	}
	return err
}

// syncDirectory syncs archive state and refreshes contact/group display names
// for active conversations without flooding the chat list with empty contacts.
func (b *Bridge) syncDirectory(forceFullArchiveSync bool) {
	b.syncArchivedFromStore()
	if !forceFullArchiveSync {
		b.mu.RLock()
		if len(b.archived) == 0 {
			forceFullArchiveSync = true
		}
		b.mu.RUnlock()
	}
	if err := b.fetchArchiveAppState(forceFullArchiveSync); err != nil {
		go func() {
			time.Sleep(6 * time.Second)
			_ = b.fetchArchiveAppState(false)
			b.syncArchivedFromStore()
		}()
	}
	b.syncArchivedFromStore()
	b.loadContacts()
	b.loadJoinedGroups()
}

func (b *Bridge) syncArchivedFromStore() {
	// Load all LID<->PN mappings and archived JIDs directly from whatsmeow.db
	// so archived chats are recognized across both @lid and @s.whatsapp.net JIDs.
	if db, err := sql.Open("sqlite3", fmt.Sprintf("file:%s?mode=ro&_busy_timeout=5000", b.dbPath())); err == nil {
		if lRows, lErr := db.Query(`SELECT lid, pn FROM whatsmeow_lid_map`); lErr == nil {
			type pair struct{ lid, pn string }
			var pairs []pair
			for lRows.Next() {
				var l, p string
				if err := lRows.Scan(&l, &p); err == nil && l != "" && p != "" {
					if !strings.Contains(l, "@") {
						l = l + "@lid"
					}
					if !strings.Contains(p, "@") {
						p = p + "@s.whatsapp.net"
					}
					pairs = append(pairs, pair{lid: l, pn: p})
				}
			}
			_ = lRows.Close()
			if len(pairs) > 0 {
				b.mu.Lock()
				for _, p := range pairs {
					b.recordJIDPairLocked(p.lid, p.pn)
				}
				b.mu.Unlock()
			}
		}

		rows, qErr := db.Query(`SELECT chat_jid FROM whatsmeow_chat_settings WHERE archived = 1`)
		if qErr == nil {
			var archivedIDs []string
			for rows.Next() {
				var cid string
				if err := rows.Scan(&cid); err == nil && cid != "" {
					archivedIDs = append(archivedIDs, cid)
				}
			}
			_ = rows.Close()
			logi("syncArchivedFromStore: whatsmeow_chat_settings archived=%d", len(archivedIDs))
			if len(archivedIDs) > 0 {
				b.mu.Lock()
				client := b.client
				for _, cid := range archivedIDs {
					aliases := b.jidAliasesLocked(client, cid)
					b.markArchivedLocked(aliases, true)
				}
				b.mu.Unlock()
			}
		} else {
			logi("syncArchivedFromStore query err: %v", qErr)
		}
		_ = db.Close()
	}

	b.mu.RLock()
	client := b.client
	ids := make([]string, 0, len(b.chats))
	for id := range b.chats {
		ids = append(ids, id)
	}
	b.mu.RUnlock()
	if client == nil {
		return
	}
	for _, id := range ids {
		b.mu.Lock()
		aliases := b.jidAliasesLocked(client, id)
		_ = b.isArchivedLocked(client, aliases)
		b.mu.Unlock()
	}
}

func (b *Bridge) loadContacts() {
	b.mu.RLock()
	client := b.client
	b.mu.RUnlock()
	if client == nil || client.Store == nil || client.Store.Contacts == nil {
		return
	}
	contacts, err := client.Store.Contacts.GetAllContacts(context.Background())
	if err != nil {
		return
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	for jid, info := range contacts {
		jidStr := jid.ToNonAD().String()
		if jidStr == "" || strings.HasSuffix(jidStr, "@broadcast") || strings.HasSuffix(jidStr, "@newsletter") {
			continue
		}
		aliases := b.jidAliasesLocked(client, jidStr)
		_ = b.isArchivedLocked(client, aliases)
		name := firstNonEmpty(info.FullName, info.PushName, info.BusinessName, info.FirstName)
		if name == "" {
			continue
		}
		for _, alias := range aliases {
			b.names[alias] = name
			if chat, ok := b.chats[alias]; ok {
				chat.Name = name
				b.saveChatAsync(*chat)
			}
		}
	}
}

func (b *Bridge) loadJoinedGroups() {
	b.mu.RLock()
	client := b.client
	b.mu.RUnlock()
	if client == nil || !client.IsConnected() {
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	groups, err := client.GetJoinedGroups(ctx)
	if err != nil {
		return
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	for _, g := range groups {
		if g == nil {
			continue
		}
		jidStr := g.JID.ToNonAD().String()
		if jidStr == "" {
			continue
		}
		aliases := b.jidAliasesLocked(client, jidStr)
		_ = b.isArchivedLocked(client, aliases)
		name := firstNonEmpty(g.Name, shortUser(jidStr))
		b.names[jidStr] = name
		if chat, ok := b.chats[jidStr]; ok {
			chat.Name = name
			b.saveChatAsync(*chat)
		}
	}
}

func (b *Bridge) ingestHistorySync(evt *events.HistorySync) {
	if evt.Data == nil {
		return
	}
	b.mu.Lock()
	defer b.mu.Unlock()

	for _, m := range evt.Data.GetPhoneNumberToLidMappings() {
		b.recordJIDPairLocked(m.GetPnJID(), m.GetLidJID())
	}

	for _, pn := range evt.Data.GetPushnames() {
		if pn.GetID() != "" && pn.GetPushname() != "" {
			b.names[pn.GetID()] = pn.GetPushname()
		}
	}

	archInHistory := 0
	for _, conv := range evt.Data.GetConversations() {
		jidStr := normalizeJIDStr(conv.GetID())
		if jidStr == "" || strings.HasSuffix(jidStr, "@broadcast") || jidStr == "status@broadcast" {
			continue
		}
		b.recordJIDPairLocked(conv.GetPnJID(), conv.GetLidJID())
		if conv.GetPnJID() != "" {
			b.recordJIDPairLocked(jidStr, conv.GetPnJID())
		}
		if conv.GetLidJID() != "" {
			b.recordJIDPairLocked(jidStr, conv.GetLidJID())
		}
		aliases := b.jidAliasesLocked(b.client, jidStr, conv.GetPnJID(), conv.GetLidJID())
		if conv.GetArchived() || conv.GetLocked() {
			archInHistory++
		}
		if conv.GetArchived() || conv.GetLocked() || b.isArchivedLocked(b.client, aliases) {
			b.markArchivedLocked(aliases, true)
		}
		displayName := firstNonEmpty(conv.GetName(), conv.GetDisplayName(), b.names[jidStr], shortUser(jidStr))

		chat, exists := b.chats[jidStr]
		if !exists {
			chat = &ChatDTO{
				ID:          jidStr,
				Name:        displayName,
				UnreadCount: int(conv.GetUnreadCount()),
				IsMuted:     conv.GetMuteEndTime() > uint64(time.Now().Unix()),
				Timestamp:   int64(conv.GetConversationTimestamp()),
			}
			b.chats[jidStr] = chat
		} else {
			if displayName != "" && displayName != shortUser(jidStr) {
				chat.Name = displayName
			}
			if ts := int64(conv.GetConversationTimestamp()); ts > chat.Timestamp {
				chat.Timestamp = ts
			}
		}

		for _, hm := range conv.GetMessages() {
			webMsg := hm.GetMessage()
			if webMsg == nil || webMsg.GetMessage() == nil {
				continue
			}
			text := extractMessageText(webMsg.GetMessage())
			if text == "" {
				continue
			}
			ts := int64(webMsg.GetMessageTimestamp())
			isFromMe := webMsg.GetKey().GetFromMe()
			msgID := webMsg.GetKey().GetID()
			sender := ""
			if !isFromMe {
				part := webMsg.GetKey().GetParticipant()
				if part != "" {
					sender = firstNonEmpty(b.names[part], shortUser(part))
				}
			} else {
				sender = "You"
			}
			imgMsg := extractImageMessage(webMsg.GetMessage())
			audioMsg := extractAudioMessage(webMsg.GetMessage())
			audioSec := 0
			if audioMsg != nil {
				audioSec = int(audioMsg.GetSeconds())
			}
			dto := &MessageDTO{
				ID:           msgID,
				Sender:       sender,
				Text:         text,
				Time:         formatTimestamp(ts),
				IsOutgoing:   isFromMe,
				HasImage:     imgMsg != nil,
				HasAudio:     audioMsg != nil,
				AudioSeconds: audioSec,
				Timestamp:    ts,
			}
			if imgMsg != nil {
				b.recordImageMediaLocked(jidStr, msgID, imgMsg, nil)
			}
			if audioMsg != nil {
				b.recordAudioMediaLocked(jidStr, msgID, audioMsg, nil)
			}
			b.appendMessageLocked(jidStr, dto)
			b.saveMessageAsync(jidStr, *dto)
			if ts >= chat.Timestamp {
				chat.Timestamp = ts
				chat.LastMessage = text
				chat.Time = formatTimestamp(ts)
			}
		}
		b.saveChatAsync(*chat)
	}
	logi("ingestHistorySync type=%v convs=%d archived=%d totalArchived=%d", evt.Data.GetSyncType(), len(evt.Data.GetConversations()), archInHistory, len(b.archived))
}

func (b *Bridge) ingestMessage(evt *events.Message) {
	if evt.Message == nil {
		return
	}
	chatJID := evt.Info.Chat.ToNonAD()
	jidStr := chatJID.String()
	if jidStr == "" || strings.HasSuffix(jidStr, "@broadcast") || jidStr == "status@broadcast" {
		return
	}

	text := extractMessageText(evt.Message)
	if text == "" {
		return
	}

	ts := evt.Info.Timestamp.Unix()
	isFromMe := evt.Info.IsFromMe
	senderJID := evt.Info.Sender.ToNonAD().String()

	b.mu.Lock()
	defer b.mu.Unlock()

	msgAliases := b.jidAliasesLocked(b.client, jidStr)
	if !evt.Info.IsGroup && !evt.Info.SenderAlt.IsEmpty() {
		altStr := evt.Info.SenderAlt.ToNonAD().String()
		b.recordJIDPairLocked(jidStr, altStr)
		msgAliases = b.jidAliasesLocked(b.client, jidStr, altStr)
	}
	_ = b.isArchivedLocked(b.client, msgAliases)

	if evt.Info.PushName != "" && !isFromMe {
		b.names[senderJID] = evt.Info.PushName
	}

	senderName := "You"
	if !isFromMe {
		senderName = firstNonEmpty(b.names[senderJID], evt.Info.PushName, shortUser(senderJID))
	}

	chat, exists := b.chats[jidStr]
	if !exists {
		chatName := firstNonEmpty(b.names[jidStr], shortUser(jidStr))
		if !evt.Info.IsGroup && !isFromMe && evt.Info.PushName != "" {
			chatName = evt.Info.PushName
		}
		chat = &ChatDTO{
			ID:   jidStr,
			Name: chatName,
		}
		b.chats[jidStr] = chat
	}

	chat.LastMessage = text
	chat.Time = formatTimestamp(ts)
	chat.Timestamp = ts
	if !isFromMe {
		chat.UnreadCount++
	}
	b.saveChatAsync(*chat)

	imgMsg := extractImageMessage(evt.Message)
	audioMsg := extractAudioMessage(evt.Message)
	audioSec := 0
	if audioMsg != nil {
		audioSec = int(audioMsg.GetSeconds())
	}
	dto := &MessageDTO{
		ID:           evt.Info.ID,
		Sender:       senderName,
		Text:         text,
		Time:         formatTimestamp(ts),
		IsOutgoing:   isFromMe,
		HasImage:     imgMsg != nil,
		HasAudio:     audioMsg != nil,
		AudioSeconds: audioSec,
		Timestamp:    ts,
	}
	if imgMsg != nil {
		b.recordImageMediaLocked(jidStr, evt.Info.ID, imgMsg, nil)
	}
	if audioMsg != nil {
		b.recordAudioMediaLocked(jidStr, evt.Info.ID, audioMsg, nil)
	}
	b.appendMessageLocked(jidStr, dto)
	b.saveMessageAsync(jidStr, *dto)

	// Resolve group name asynchronously if missing
	if evt.Info.IsGroup && chat.Name == shortUser(jidStr) {
		go b.resolveGroupName(chatJID)
	}
}

func (b *Bridge) resolveGroupName(jid types.JID) {
	b.mu.RLock()
	client := b.client
	b.mu.RUnlock()
	if client == nil {
		return
	}
	info, err := client.GetGroupInfo(context.Background(), jid)
	if err != nil || info == nil || info.Name == "" {
		return
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	jidStr := jid.ToNonAD().String()
	b.names[jidStr] = info.Name
	if chat, ok := b.chats[jidStr]; ok {
		chat.Name = info.Name
		b.saveChatAsync(*chat)
	}
}

func (b *Bridge) appendMessageLocked(jidStr string, msg *MessageDTO) {
	list := b.messages[jidStr]
	for _, existing := range list {
		if existing.ID != "" && existing.ID == msg.ID {
			if msg.HasImage && !existing.HasImage {
				existing.HasImage = true
			}
			if msg.HasAudio && !existing.HasAudio {
				existing.HasAudio = true
			}
			if msg.AudioSeconds > 0 && existing.AudioSeconds == 0 {
				existing.AudioSeconds = msg.AudioSeconds
			}
			return
		}
	}
	list = append(list, msg)
	sort.Slice(list, func(i, j int) bool {
		return list[i].Timestamp < list[j].Timestamp
	})
	if len(list) > 150 {
		list = list[len(list)-150:]
	}
	b.messages[jidStr] = list
}

func (b *Bridge) requestOlderMessages(chatID string) error {
	b.mu.RLock()
	client := b.client
	msgs := b.messages[chatID]
	var oldest *MessageDTO
	if len(msgs) > 0 {
		oldest = msgs[0]
	}
	b.mu.RUnlock()

	if client == nil || !client.IsConnected() || client.Store.ID == nil {
		return fmt.Errorf("not connected")
	}
	if oldest == nil {
		return fmt.Errorf("no baseline message to fetch older history")
	}
	chatJID, err := types.ParseJID(chatID)
	if err != nil {
		return err
	}
	info := &types.MessageInfo{
		MessageSource: types.MessageSource{
			Chat:     chatJID,
			IsFromMe: oldest.IsOutgoing,
		},
		ID:        oldest.ID,
		Timestamp: time.Unix(oldest.Timestamp, 0),
	}
	req := client.BuildHistorySyncRequest(info, 50)
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	_, err = client.SendMessage(ctx, client.Store.ID.ToNonAD(), req)
	return err
}

func (b *Bridge) sendMessage(chatID, text string) error {
	b.mu.RLock()
	client := b.client
	b.mu.RUnlock()
	if client == nil || !client.IsConnected() {
		return fmt.Errorf("not connected to WhatsApp")
	}

	jid, err := types.ParseJID(chatID)
	if err != nil {
		return fmt.Errorf("invalid chat id: %w", err)
	}

	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()

	resp, err := client.SendMessage(ctx, jid, &waE2E.Message{
		Conversation: proto.String(text),
	})
	if err != nil {
		return err
	}

	ts := resp.Timestamp.Unix()
	if ts == 0 {
		ts = time.Now().Unix()
	}

	b.mu.Lock()
	defer b.mu.Unlock()
	jidStr := jid.ToNonAD().String()
	if chat, ok := b.chats[jidStr]; ok {
		chat.LastMessage = text
		chat.Time = formatTimestamp(ts)
		chat.Timestamp = ts
		chat.UnreadCount = 0
		b.saveChatAsync(*chat)
	}
	dto := &MessageDTO{
		ID:         resp.ID,
		Sender:     "You",
		Text:       text,
		Time:       formatTimestamp(ts),
		IsOutgoing: true,
		Timestamp:  ts,
	}
	b.appendMessageLocked(jidStr, dto)
	b.saveMessageAsync(jidStr, *dto)
	return nil
}

func (b *Bridge) sendImage(chatID, caption, mimeType string, width, height uint32, data, thumbnail []byte) error {
	if len(data) == 0 {
		return fmt.Errorf("empty image data")
	}
	if mimeType == "" {
		mimeType = http.DetectContentType(data)
		if !strings.HasPrefix(mimeType, "image/") {
			mimeType = "image/jpeg"
		}
	}

	b.mu.RLock()
	client := b.client
	b.mu.RUnlock()
	if client == nil || !client.IsConnected() {
		return fmt.Errorf("not connected to WhatsApp")
	}

	jid, err := types.ParseJID(chatID)
	if err != nil {
		return fmt.Errorf("invalid chat id: %w", err)
	}

	ctx, cancel := context.WithTimeout(context.Background(), 45*time.Second)
	defer cancel()

	uploaded, err := client.Upload(ctx, data, whatsmeow.MediaImage)
	if err != nil {
		return fmt.Errorf("upload failed: %w", err)
	}

	fileLen := uploaded.FileLength
	imageMsg := &waE2E.ImageMessage{
		Mimetype:      proto.String(mimeType),
		URL:           &uploaded.URL,
		DirectPath:    &uploaded.DirectPath,
		MediaKey:      uploaded.MediaKey,
		FileEncSHA256: uploaded.FileEncSHA256,
		FileSHA256:    uploaded.FileSHA256,
		FileLength:    &fileLen,
	}
	if strings.TrimSpace(caption) != "" {
		imageMsg.Caption = proto.String(strings.TrimSpace(caption))
	}
	if width > 0 {
		w := width
		imageMsg.Width = &w
	}
	if height > 0 {
		h := height
		imageMsg.Height = &h
	}
	if len(thumbnail) > 0 {
		imageMsg.JPEGThumbnail = thumbnail
	}

	resp, err := client.SendMessage(ctx, jid, &waE2E.Message{
		ImageMessage: imageMsg,
	})
	if err != nil {
		return err
	}

	ts := resp.Timestamp.Unix()
	if ts == 0 {
		ts = time.Now().Unix()
	}

	preview := "[Photo]"
	if strings.TrimSpace(caption) != "" {
		preview = "[Photo] " + strings.TrimSpace(caption)
	}

	b.mu.Lock()
	defer b.mu.Unlock()
	jidStr := jid.ToNonAD().String()
	if chat, ok := b.chats[jidStr]; ok {
		chat.LastMessage = preview
		chat.Time = formatTimestamp(ts)
		chat.Timestamp = ts
		chat.UnreadCount = 0
		b.saveChatAsync(*chat)
	}
	dto := &MessageDTO{
		ID:         resp.ID,
		Sender:     "You",
		Text:       preview,
		Time:       formatTimestamp(ts),
		IsOutgoing: true,
		HasImage:   true,
		Timestamp:  ts,
	}
	b.recordImageMediaLocked(jidStr, resp.ID, imageMsg, data)
	b.appendMessageLocked(jidStr, dto)
	b.saveMessageAsync(jidStr, *dto)
	return nil
}

func (b *Bridge) sendAudio(chatID, mimeType string, seconds uint32, ptt bool, data, waveform []byte) error {
	if len(data) == 0 {
		return fmt.Errorf("empty audio data")
	}
	if strings.TrimSpace(mimeType) == "" {
		mimeType = "audio/ogg; codecs=opus"
	}
	// WhatsApp mobile PTT players strictly require Ogg/Opus containers; fall back to non-PTT if non-Ogg
	if ptt && (len(data) < 4 || string(data[:4]) != "OggS") {
		logi("sendAudio: non-Ogg payload (%d bytes), disabling PTT flag", len(data))
		ptt = false
	}

	b.mu.RLock()
	client := b.client
	b.mu.RUnlock()
	if client == nil || !client.IsConnected() {
		return fmt.Errorf("not connected to WhatsApp")
	}

	jid, err := types.ParseJID(chatID)
	if err != nil {
		return fmt.Errorf("invalid chat id: %w", err)
	}

	ctx, cancel := context.WithTimeout(context.Background(), 45*time.Second)
	defer cancel()

	uploaded, err := client.Upload(ctx, data, whatsmeow.MediaAudio)
	if err != nil {
		return fmt.Errorf("upload failed: %w", err)
	}

	fileLen := uploaded.FileLength
	nowSec := time.Now().Unix()
	audioMsg := &waE2E.AudioMessage{
		Mimetype:          proto.String(mimeType),
		URL:               &uploaded.URL,
		DirectPath:        &uploaded.DirectPath,
		MediaKey:          uploaded.MediaKey,
		MediaKeyTimestamp: &nowSec,
		FileEncSHA256:     uploaded.FileEncSHA256,
		FileSHA256:        uploaded.FileSHA256,
		FileLength:        &fileLen,
		PTT:               proto.Bool(ptt),
	}
	if seconds > 0 {
		s := seconds
		audioMsg.Seconds = &s
	}
	if len(waveform) > 0 {
		audioMsg.Waveform = waveform
	}

	resp, err := client.SendMessage(ctx, jid, &waE2E.Message{
		AudioMessage: audioMsg,
	})
	if err != nil {
		return err
	}

	ts := resp.Timestamp.Unix()
	if ts == 0 {
		ts = time.Now().Unix()
	}

	preview := "[Voice Message]"

	b.mu.Lock()
	defer b.mu.Unlock()
	jidStr := jid.ToNonAD().String()
	if chat, ok := b.chats[jidStr]; ok {
		chat.LastMessage = preview
		chat.Time = formatTimestamp(ts)
		chat.Timestamp = ts
		chat.UnreadCount = 0
		b.saveChatAsync(*chat)
	}
	dto := &MessageDTO{
		ID:           resp.ID,
		Sender:       "You",
		Text:         preview,
		Time:         formatTimestamp(ts),
		IsOutgoing:   true,
		HasAudio:     true,
		AudioSeconds: int(seconds),
		Timestamp:    ts,
	}
	b.recordAudioMediaLocked(jidStr, resp.ID, audioMsg, data)
	b.appendMessageLocked(jidStr, dto)
	b.saveMessageAsync(jidStr, *dto)
	return nil
}

func (b *Bridge) pairPhone(phone string) (string, error) {
	digits := digitsOnly(phone)
	if len(digits) < 7 {
		return "", fmt.Errorf("invalid phone number")
	}

	b.mu.RLock()
	client := b.client
	b.mu.RUnlock()
	if client == nil {
		return "", fmt.Errorf("client not initialized")
	}
	if !client.IsConnected() {
		if err := client.Connect(); err != nil {
			return "", err
		}
	}

	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()

	code, err := client.PairPhone(ctx, digits, true, whatsmeow.PairClientChrome, "WaLight (Wear OS)")
	if err != nil {
		return "", err
	}

	b.mu.Lock()
	b.pairingCode = code
	b.state = "PAIRING_CODE"
	b.detail = "Enter code in WhatsApp → Linked Devices"
	b.mu.Unlock()
	return code, nil
}

func (b *Bridge) resetSession() {
	b.mu.Lock()
	client := b.client
	b.chats = make(map[string]*ChatDTO)
	b.messages = make(map[string][]*MessageDTO)
	b.media = make(map[string]*MediaRecord)
	b.names = make(map[string]string)
	b.archived = make(map[string]bool)
	b.jidPairs = make(map[string]string)
	if b.cacheDB != nil {
		_, _ = b.cacheDB.Exec(`DELETE FROM chats; DELETE FROM messages; DELETE FROM message_media; DELETE FROM archived_chats;`)
	}
	_ = os.RemoveAll(b.mediaDir())
	b.mu.Unlock()

	if client != nil {
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		_ = client.Logout(ctx)
		cancel()
		client.Disconnect()
	}
	_ = os.Remove(b.dbPath())
	_ = os.Remove(b.dbPath() + "-wal")
	_ = os.Remove(b.dbPath() + "-shm")
	go b.initClient()
}

func (b *Bridge) startHTTP(port int) {
	mux := http.NewServeMux()

	mux.HandleFunc("/state", func(w http.ResponseWriter, r *http.Request) {
		b.mu.RLock()
		archivedCount := 0
		for _, c := range b.chats {
			if c.Timestamp <= 1 && c.LastMessage == "" {
				continue
			}
			if b.isChatArchivedFastLocked(c.ID) {
				archivedCount++
			}
		}
		dto := StateDTO{
			State:         b.state,
			Detail:        b.detail,
			QrCode:        b.qrCode,
			PairingCode:   b.pairingCode,
			ArchivedCount: archivedCount,
		}
		b.mu.RUnlock()
		writeJSON(w, dto)
	})

	mux.HandleFunc("/chats", func(w http.ResponseWriter, r *http.Request) {
		query := strings.ToLower(strings.TrimSpace(r.URL.Query().Get("q")))
		wantArchived := r.URL.Query().Get("archived") == "true"
		limit := 500
		if lStr := r.URL.Query().Get("limit"); lStr != "" {
			if parsed, err := strconv.Atoi(lStr); err == nil && parsed > 0 {
				limit = parsed
			}
		}

		b.mu.RLock()
		list := make([]*ChatDTO, 0, len(b.chats))
		for _, c := range b.chats {
			if c.Timestamp <= 1 && c.LastMessage == "" {
				continue
			}
			isArch := b.isChatArchivedFastLocked(c.ID)
			if wantArchived != isArch {
				continue
			}
			if query != "" {
				if !strings.Contains(strings.ToLower(c.Name), query) &&
					!strings.Contains(strings.ToLower(c.LastMessage), query) {
					continue
				}
			}
			copyC := *c
			list = append(list, &copyC)
		}
		b.mu.RUnlock()

		sort.Slice(list, func(i, j int) bool {
			if list[i].Timestamp != list[j].Timestamp {
				return list[i].Timestamp > list[j].Timestamp
			}
			return strings.ToLower(list[i].Name) < strings.ToLower(list[j].Name)
		})
		if len(list) > limit {
			list = list[:limit]
		}
		writeJSON(w, list)
	})

	mux.HandleFunc("/messages", func(w http.ResponseWriter, r *http.Request) {
		chatID := r.URL.Query().Get("chatId")
		b.mu.Lock()
		if chat, ok := b.chats[chatID]; ok && chat.UnreadCount > 0 {
			chat.UnreadCount = 0
			b.saveChatAsync(*chat)
		}
		src := b.messages[chatID]
		list := make([]*MessageDTO, len(src))
		for i, m := range src {
			copyM := *m
			list[i] = &copyM
		}
		b.mu.Unlock()
		writeJSON(w, list)
	})

	mux.HandleFunc("/sync-directory", func(w http.ResponseWriter, r *http.Request) {
		go b.syncDirectory(true)
		writeJSON(w, map[string]interface{}{"ok": true})
	})

	mux.HandleFunc("/load-older", func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			ChatID string `json:"chatId"`
		}
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			writeJSON(w, map[string]interface{}{"ok": false, "error": err.Error()})
			return
		}
		if err := b.requestOlderMessages(req.ChatID); err != nil {
			writeJSON(w, map[string]interface{}{"ok": false, "error": err.Error()})
			return
		}
		writeJSON(w, map[string]interface{}{"ok": true})
	})

	mux.HandleFunc("/send", func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			ChatID string `json:"chatId"`
			Text   string `json:"text"`
		}
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			writeJSON(w, map[string]interface{}{"ok": false, "error": err.Error()})
			return
		}
		if err := b.sendMessage(req.ChatID, req.Text); err != nil {
			writeJSON(w, map[string]interface{}{"ok": false, "error": err.Error()})
			return
		}
		writeJSON(w, map[string]interface{}{"ok": true})
	})

	mux.HandleFunc("/send-image", func(w http.ResponseWriter, r *http.Request) {
		r.Body = http.MaxBytesReader(w, r.Body, 24<<20)
		var req struct {
			ChatID    string `json:"chatId"`
			Caption   string `json:"caption"`
			MimeType  string `json:"mimeType"`
			Width     uint32 `json:"width"`
			Height    uint32 `json:"height"`
			Data      []byte `json:"data"`
			Thumbnail []byte `json:"thumbnail"`
		}
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			writeJSON(w, map[string]interface{}{"ok": false, "error": err.Error()})
			return
		}
		if err := b.sendImage(req.ChatID, req.Caption, req.MimeType, req.Width, req.Height, req.Data, req.Thumbnail); err != nil {
			writeJSON(w, map[string]interface{}{"ok": false, "error": err.Error()})
			return
		}
		writeJSON(w, map[string]interface{}{"ok": true})
	})

	mux.HandleFunc("/send-audio", func(w http.ResponseWriter, r *http.Request) {
		r.Body = http.MaxBytesReader(w, r.Body, 16<<20)
		var req struct {
			ChatID   string `json:"chatId"`
			MimeType string `json:"mimeType"`
			Seconds  uint32 `json:"seconds"`
			PTT      bool   `json:"ptt"`
			Data     []byte `json:"data"`
			Waveform []byte `json:"waveform"`
		}
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			writeJSON(w, map[string]interface{}{"ok": false, "error": err.Error()})
			return
		}
		if err := b.sendAudio(req.ChatID, req.MimeType, req.Seconds, req.PTT, req.Data, req.Waveform); err != nil {
			writeJSON(w, map[string]interface{}{"ok": false, "error": err.Error()})
			return
		}
		writeJSON(w, map[string]interface{}{"ok": true})
	})

	mux.HandleFunc("/pair-phone", func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			Phone string `json:"phone"`
		}
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			writeJSON(w, map[string]interface{}{"ok": false, "error": err.Error()})
			return
		}
		code, err := b.pairPhone(req.Phone)
		if err != nil {
			writeJSON(w, map[string]interface{}{"ok": false, "error": err.Error()})
			return
		}
		writeJSON(w, map[string]interface{}{"ok": true, "code": code})
	})

	mux.HandleFunc("/reconnect", func(w http.ResponseWriter, r *http.Request) {
		go b.initClient()
		writeJSON(w, map[string]interface{}{"ok": true})
	})

	mux.HandleFunc("/logout", func(w http.ResponseWriter, r *http.Request) {
		go b.resetSession()
		writeJSON(w, map[string]interface{}{"ok": true})
	})

	b.callMgr.registerRoutes(mux)
	b.registerMediaRoutes(mux)

	addr := fmt.Sprintf("127.0.0.1:%d", port)
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		b.setState("ERROR", "Local server error: "+err.Error())
		return
	}
	_ = http.Serve(ln, mux)
}

func extractMessageText(msg *waE2E.Message) string {
	msg = unwrapInnerMessage(msg)
	if msg == nil {
		return ""
	}
	if t := msg.GetConversation(); t != "" {
		return t
	}
	if ext := msg.GetExtendedTextMessage(); ext != nil && ext.GetText() != "" {
		return ext.GetText()
	}
	if img := msg.GetImageMessage(); img != nil {
		if cap := img.GetCaption(); cap != "" {
			return "[Photo] " + cap
		}
		return "[Photo]"
	}
	if vid := msg.GetVideoMessage(); vid != nil {
		if cap := vid.GetCaption(); cap != "" {
			return "[Video] " + cap
		}
		return "[Video]"
	}
	if msg.GetAudioMessage() != nil {
		return "[Voice Message]"
	}
	if msg.GetStickerMessage() != nil {
		return "[Sticker]"
	}
	if doc := msg.GetDocumentMessage(); doc != nil {
		if name := doc.GetFileName(); name != "" {
			return "[File] " + name
		}
		return "[Document]"
	}
	if msg.GetLocationMessage() != nil {
		return "[Location]"
	}
	return ""
}

func formatTimestamp(ts int64) string {
	if ts <= 0 {
		return ""
	}
	t := time.Unix(ts, 0).Local()
	now := time.Now().Local()
	if t.Year() == now.Year() && t.YearDay() == now.YearDay() {
		return t.Format("15:04")
	}
	return t.Format("02/01")
}

func shortUser(jid string) string {
	if idx := strings.Index(jid, "@"); idx > 0 {
		return jid[:idx]
	}
	return jid
}

func firstNonEmpty(vals ...string) string {
	for _, v := range vals {
		if strings.TrimSpace(v) != "" {
			return strings.TrimSpace(v)
		}
	}
	return ""
}

func digitsOnly(s string) string {
	var b strings.Builder
	for _, r := range s {
		if unicode.IsDigit(r) {
			b.WriteRune(r)
		}
	}
	return b.String()
}

func writeJSON(w http.ResponseWriter, v interface{}) {
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(v)
}

//export StartWaBridge
func StartWaBridge(dataDir *C.char, port C.int) C.int {
	dir := C.GoString(dataDir)
	p := int(port)
	startOnce.Do(func() {
		audioPort := p + 1
		globalBridge = newBridge(dir, audioPort)
		go globalBridge.callMgr.startAudioServer()
		go globalBridge.startHTTP(p)
		go globalBridge.initClient()
	})
	return 0
}

func main() {}
