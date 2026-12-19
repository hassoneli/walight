package main

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/polymorfa/hypermeow/proto/waE2E"
	"google.golang.org/protobuf/proto"
)

const maxMediaCacheBytes = 40 << 20 // 40 MB cap on watch storage

type MediaRecord struct {
	ChatID     string
	MsgID      string
	MimeType   string
	ThumbBytes []byte
	ProtoBytes []byte
	FilePath   string
}

type mediaDownloadGate struct {
	mu       sync.Mutex
	inFlight map[string]*mediaDownloadCall
}

type mediaDownloadCall struct {
	done chan struct{}
	data []byte
	mime string
	err  error
}

func newMediaDownloadGate() *mediaDownloadGate {
	return &mediaDownloadGate{
		inFlight: make(map[string]*mediaDownloadCall),
	}
}

func mediaKey(chatID, msgID string) string {
	return chatID + "\x00" + msgID
}

func (b *Bridge) mediaDir() string {
	return filepath.Join(b.dataDir, "media")
}

func (b *Bridge) mediaFilePathFor(chatID, msgID, mimeType string) string {
	sum := sha256.Sum256([]byte(chatID + "|" + msgID))
	ext := ".img"
	switch strings.ToLower(strings.TrimSpace(mimeType)) {
	case "image/jpeg", "image/jpg":
		ext = ".jpg"
	case "image/png":
		ext = ".png"
	case "image/webp":
		ext = ".webp"
	}
	return filepath.Join(b.mediaDir(), hex.EncodeToString(sum[:12])+ext)
}

func unwrapInnerMessage(msg *waE2E.Message) *waE2E.Message {
	for i := 0; i < 4 && msg != nil; i++ {
		if eph := msg.GetEphemeralMessage(); eph != nil && eph.GetMessage() != nil {
			msg = eph.GetMessage()
			continue
		}
		if edited := msg.GetEditedMessage(); edited != nil && edited.GetMessage() != nil {
			msg = edited.GetMessage()
			continue
		}
		if vo := msg.GetViewOnceMessage(); vo != nil && vo.GetMessage() != nil {
			msg = vo.GetMessage()
			continue
		}
		if vo2 := msg.GetViewOnceMessageV2(); vo2 != nil && vo2.GetMessage() != nil {
			msg = vo2.GetMessage()
			continue
		}
		break
	}
	return msg
}

func extractImageMessage(msg *waE2E.Message) *waE2E.ImageMessage {
	inner := unwrapInnerMessage(msg)
	if inner == nil {
		return nil
	}
	return inner.GetImageMessage()
}

func (b *Bridge) recordImageMediaLocked(chatID, msgID string, imgMsg *waE2E.ImageMessage, preloadedBytes []byte) {
	if chatID == "" || msgID == "" || imgMsg == nil {
		return
	}
	mime := strings.TrimSpace(imgMsg.GetMimetype())
	if mime == "" {
		mime = "image/jpeg"
	}

	// Store compact protobuf without duplicating JPEGThumbnail inside proto_bytes
	metaCopy, ok := proto.Clone(imgMsg).(*waE2E.ImageMessage)
	var protoBytes []byte
	if ok && metaCopy != nil {
		metaCopy.JPEGThumbnail = nil
		protoBytes, _ = proto.Marshal(metaCopy)
	}

	var thumbBytes []byte
	if rawThumb := imgMsg.GetJPEGThumbnail(); len(rawThumb) > 0 {
		thumbBytes = append([]byte(nil), rawThumb...)
	}

	key := mediaKey(chatID, msgID)
	existing := b.media[key]
	filePath := ""
	if existing != nil {
		filePath = existing.FilePath
		if len(thumbBytes) == 0 {
			thumbBytes = existing.ThumbBytes
		}
		if len(protoBytes) == 0 {
			protoBytes = existing.ProtoBytes
		}
	}

	if len(preloadedBytes) > 0 {
		targetPath := b.mediaFilePathFor(chatID, msgID, mime)
		if err := os.MkdirAll(b.mediaDir(), 0o700); err == nil {
			if err := os.WriteFile(targetPath, preloadedBytes, 0o600); err == nil {
				filePath = targetPath
				go b.pruneMediaCache()
			}
		}
	}

	rec := &MediaRecord{
		ChatID:     chatID,
		MsgID:      msgID,
		MimeType:   mime,
		ThumbBytes: thumbBytes,
		ProtoBytes: protoBytes,
		FilePath:   filePath,
	}
	b.media[key] = rec
	b.saveMediaAsync(*rec)
}

func (b *Bridge) saveMediaAsync(rec MediaRecord) {
	if b.cacheDB == nil || rec.ChatID == "" || rec.MsgID == "" {
		return
	}
	b.enqueueDBWrite(func() {
		_, _ = b.cacheDB.Exec(
			`INSERT INTO message_media (chat_id, msg_id, mime_type, thumb_bytes, proto_bytes, file_path)
			 VALUES (?, ?, ?, ?, ?, ?)
			 ON CONFLICT(chat_id, msg_id) DO UPDATE SET
			   mime_type = CASE WHEN excluded.mime_type != '' THEN excluded.mime_type ELSE message_media.mime_type END,
			   thumb_bytes = CASE WHEN length(excluded.thumb_bytes) > 0 THEN excluded.thumb_bytes ELSE message_media.thumb_bytes END,
			   proto_bytes = CASE WHEN length(excluded.proto_bytes) > 0 THEN excluded.proto_bytes ELSE message_media.proto_bytes END,
			   file_path = CASE WHEN excluded.file_path != '' THEN excluded.file_path ELSE message_media.file_path END`,
			rec.ChatID, rec.MsgID, rec.MimeType, rec.ThumbBytes, rec.ProtoBytes, rec.FilePath,
		)
	})
}

func (b *Bridge) findMediaRecord(chatID, msgID string) *MediaRecord {
	b.mu.RLock()
	defer b.mu.RUnlock()
	if rec, ok := b.media[mediaKey(chatID, msgID)]; ok && rec != nil {
		copyRec := *rec
		return &copyRec
	}
	// Check JID alias pair (e.g., @lid vs @s.whatsapp.net)
	if alt, ok := b.jidPairs[chatID]; ok && alt != "" {
		if rec, ok := b.media[mediaKey(alt, msgID)]; ok && rec != nil {
			copyRec := *rec
			return &copyRec
		}
	}
	return nil
}

func (b *Bridge) getOrDownloadImage(chatID, msgID string) ([]byte, string, error) {
	rec := b.findMediaRecord(chatID, msgID)
	if rec == nil {
		return nil, "", fmt.Errorf("image metadata not found")
	}

	mime := rec.MimeType
	if mime == "" {
		mime = "image/jpeg"
	}

	if rec.FilePath != "" {
		if data, err := os.ReadFile(rec.FilePath); err == nil && len(data) > 0 {
			return data, mime, nil
		}
	}

	if len(rec.ProtoBytes) == 0 {
		if len(rec.ThumbBytes) > 0 {
			return rec.ThumbBytes, "image/jpeg", nil
		}
		return nil, "", fmt.Errorf("image cannot be downloaded")
	}

	key := mediaKey(rec.ChatID, rec.MsgID)
	b.mediaGate.mu.Lock()
	if existing, ok := b.mediaGate.inFlight[key]; ok {
		b.mediaGate.mu.Unlock()
		<-existing.done
		return existing.data, existing.mime, existing.err
	}
	call := &mediaDownloadCall{done: make(chan struct{})}
	b.mediaGate.inFlight[key] = call
	b.mediaGate.mu.Unlock()

	defer func() {
		close(call.done)
		b.mediaGate.mu.Lock()
		delete(b.mediaGate.inFlight, key)
		b.mediaGate.mu.Unlock()
	}()

	b.mu.RLock()
	client := b.client
	b.mu.RUnlock()
	if client == nil || !client.IsConnected() {
		call.err = fmt.Errorf("not connected to WhatsApp")
		return nil, "", call.err
	}

	var imgMsg waE2E.ImageMessage
	if err := proto.Unmarshal(rec.ProtoBytes, &imgMsg); err != nil {
		call.err = fmt.Errorf("invalid image metadata: %w", err)
		return nil, "", call.err
	}

	ctx, cancel := context.WithTimeout(context.Background(), 35*time.Second)
	defer cancel()

	data, err := client.Download(ctx, &imgMsg)
	if err != nil {
		logi("image download failed chat=%s msg=%s err=%v", rec.ChatID, rec.MsgID, err)
		call.err = fmt.Errorf("download failed: %w", err)
		return nil, "", call.err
	}
	if len(data) == 0 {
		call.err = fmt.Errorf("empty image payload")
		return nil, "", call.err
	}

	detectedMime := http.DetectContentType(data)
	if strings.HasPrefix(detectedMime, "image/") {
		mime = detectedMime
	}

	targetPath := b.mediaFilePathFor(rec.ChatID, rec.MsgID, mime)
	if err := os.MkdirAll(b.mediaDir(), 0o700); err == nil {
		if err := os.WriteFile(targetPath, data, 0o600); err == nil {
			b.mu.Lock()
			if liveRec, ok := b.media[key]; ok && liveRec != nil {
				liveRec.FilePath = targetPath
				liveRec.MimeType = mime
				b.saveMediaAsync(*liveRec)
			}
			b.mu.Unlock()
			go b.pruneMediaCache()
		}
	}

	call.data = data
	call.mime = mime
	return data, mime, nil
}

func (b *Bridge) pruneMediaCache() {
	entries, err := os.ReadDir(b.mediaDir())
	if err != nil {
		return
	}
	type fileStat struct {
		path    string
		size    int64
		modTime time.Time
	}
	var files []fileStat
	var total int64
	for _, entry := range entries {
		if entry.IsDir() {
			continue
		}
		info, err := entry.Info()
		if err != nil {
			continue
		}
		sz := info.Size()
		total += sz
		files = append(files, fileStat{
			path:    filepath.Join(b.mediaDir(), entry.Name()),
			size:    sz,
			modTime: info.ModTime(),
		})
	}
	if total <= maxMediaCacheBytes {
		return
	}
	sort.Slice(files, func(i, j int) bool {
		return files[i].modTime.Before(files[j].modTime)
	})
	for _, f := range files {
		if total <= maxMediaCacheBytes*3/4 {
			break
		}
		if err := os.Remove(f.path); err == nil {
			total -= f.size
		}
	}
}

func (b *Bridge) registerMediaRoutes(mux *http.ServeMux) {
	mux.HandleFunc("/media/thumb", func(w http.ResponseWriter, r *http.Request) {
		chatID := r.URL.Query().Get("chatId")
		msgID := r.URL.Query().Get("msgId")
		rec := b.findMediaRecord(chatID, msgID)
		if rec == nil {
			http.Error(w, "not found", http.StatusNotFound)
			return
		}
		// Prefer inline thumbnail for fast chat scrolling; fall back to cached full image
		if len(rec.ThumbBytes) > 0 {
			w.Header().Set("Content-Type", "image/jpeg")
			w.Header().Set("Cache-Control", "private, max-age=86400")
			_, _ = w.Write(rec.ThumbBytes)
			return
		}
		if rec.FilePath != "" {
			if data, err := os.ReadFile(rec.FilePath); err == nil && len(data) > 0 {
				mime := rec.MimeType
				if mime == "" {
					mime = "image/jpeg"
				}
				w.Header().Set("Content-Type", mime)
				w.Header().Set("Cache-Control", "private, max-age=86400")
				_, _ = w.Write(data)
				return
			}
		}
		http.Error(w, "no thumbnail", http.StatusNotFound)
	})

	mux.HandleFunc("/media/image", func(w http.ResponseWriter, r *http.Request) {
		chatID := r.URL.Query().Get("chatId")
		msgID := r.URL.Query().Get("msgId")
		data, mime, err := b.getOrDownloadImage(chatID, msgID)
		if err != nil {
			w.Header().Set("Content-Type", "application/json")
			w.WriteHeader(http.StatusBadGateway)
			writeJSON(w, map[string]interface{}{"ok": false, "error": err.Error()})
			return
		}
		w.Header().Set("Content-Type", mime)
		w.Header().Set("Cache-Control", "private, max-age=86400")
		_, _ = w.Write(data)
	})
}
