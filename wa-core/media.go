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

const (
	maxMediaCacheBytes = 40 << 20 // 40 MB cap on watch storage
	mediaKindImage     = "image"
	mediaKindAudio     = "audio"
)

type MediaRecord struct {
	ChatID     string
	MsgID      string
	Kind       string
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

func (b *Bridge) mediaFilePathFor(chatID, msgID, kind, mimeType string) string {
	sum := sha256.Sum256([]byte(chatID + "|" + msgID + "|" + kind))
	ext := ".bin"
	lower := strings.ToLower(strings.TrimSpace(mimeType))
	switch {
	case strings.Contains(lower, "jpeg") || strings.Contains(lower, "jpg"):
		ext = ".jpg"
	case strings.Contains(lower, "png"):
		ext = ".png"
	case strings.Contains(lower, "webp"):
		ext = ".webp"
	case strings.Contains(lower, "ogg") || strings.Contains(lower, "opus"):
		ext = ".ogg"
	case strings.Contains(lower, "mp4") || strings.Contains(lower, "m4a") || strings.Contains(lower, "aac"):
		ext = ".m4a"
	case strings.Contains(lower, "mpeg") || strings.Contains(lower, "mp3"):
		ext = ".mp3"
	case kind == mediaKindImage:
		ext = ".img"
	case kind == mediaKindAudio:
		ext = ".ogg"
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

func extractAudioMessage(msg *waE2E.Message) *waE2E.AudioMessage {
	inner := unwrapInnerMessage(msg)
	if inner == nil {
		return nil
	}
	return inner.GetAudioMessage()
}

func (b *Bridge) recordImageMediaLocked(chatID, msgID string, imgMsg *waE2E.ImageMessage, preloadedBytes []byte) {
	if chatID == "" || msgID == "" || imgMsg == nil {
		return
	}
	mime := strings.TrimSpace(imgMsg.GetMimetype())
	if mime == "" {
		mime = "image/jpeg"
	}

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

	b.saveMediaRecordLocked(chatID, msgID, mediaKindImage, mime, thumbBytes, protoBytes, preloadedBytes)
}

func (b *Bridge) recordAudioMediaLocked(chatID, msgID string, audioMsg *waE2E.AudioMessage, preloadedBytes []byte) {
	if chatID == "" || msgID == "" || audioMsg == nil {
		return
	}
	mime := strings.TrimSpace(audioMsg.GetMimetype())
	if mime == "" {
		mime = "audio/ogg; codecs=opus"
	}

	protoBytes, _ := proto.Marshal(audioMsg)
	b.saveMediaRecordLocked(chatID, msgID, mediaKindAudio, mime, nil, protoBytes, preloadedBytes)
}

func (b *Bridge) saveMediaRecordLocked(
	chatID, msgID, kind, mime string,
	thumbBytes, protoBytes, preloadedBytes []byte,
) {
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
		targetPath := b.mediaFilePathFor(chatID, msgID, kind, mime)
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
		Kind:       kind,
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
	kind := rec.Kind
	if kind == "" {
		kind = mediaKindImage
	}
	b.enqueueDBWrite(func() {
		_, _ = b.cacheDB.Exec(
			`INSERT INTO message_media (chat_id, msg_id, media_kind, mime_type, thumb_bytes, proto_bytes, file_path)
			 VALUES (?, ?, ?, ?, ?, ?, ?)
			 ON CONFLICT(chat_id, msg_id) DO UPDATE SET
			   media_kind = CASE WHEN excluded.media_kind != '' THEN excluded.media_kind ELSE message_media.media_kind END,
			   mime_type = CASE WHEN excluded.mime_type != '' THEN excluded.mime_type ELSE message_media.mime_type END,
			   thumb_bytes = CASE WHEN length(excluded.thumb_bytes) > 0 THEN excluded.thumb_bytes ELSE message_media.thumb_bytes END,
			   proto_bytes = CASE WHEN length(excluded.proto_bytes) > 0 THEN excluded.proto_bytes ELSE message_media.proto_bytes END,
			   file_path = CASE WHEN excluded.file_path != '' THEN excluded.file_path ELSE message_media.file_path END`,
			rec.ChatID, rec.MsgID, kind, rec.MimeType, rec.ThumbBytes, rec.ProtoBytes, rec.FilePath,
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
	if alt, ok := b.jidPairs[chatID]; ok && alt != "" {
		if rec, ok := b.media[mediaKey(alt, msgID)]; ok && rec != nil {
			copyRec := *rec
			return &copyRec
		}
	}
	return nil
}

func (b *Bridge) getOrDownloadImage(chatID, msgID string) ([]byte, string, error) {
	return b.getOrDownloadMedia(chatID, msgID, mediaKindImage)
}

func (b *Bridge) getOrDownloadAudio(chatID, msgID string) ([]byte, string, error) {
	return b.getOrDownloadMedia(chatID, msgID, mediaKindAudio)
}

func (b *Bridge) getOrDownloadMedia(chatID, msgID, expectedKind string) ([]byte, string, error) {
	rec := b.findMediaRecord(chatID, msgID)
	if rec == nil {
		return nil, "", fmt.Errorf("%s metadata not found", expectedKind)
	}

	mime := rec.MimeType
	if mime == "" {
		if expectedKind == mediaKindAudio {
			mime = "audio/ogg; codecs=opus"
		} else {
			mime = "image/jpeg"
		}
	}

	if rec.FilePath != "" {
		if data, err := os.ReadFile(rec.FilePath); err == nil && len(data) > 0 {
			return data, mime, nil
		}
	}

	if len(rec.ProtoBytes) == 0 {
		if expectedKind == mediaKindImage && len(rec.ThumbBytes) > 0 {
			return rec.ThumbBytes, "image/jpeg", nil
		}
		return nil, "", fmt.Errorf("%s cannot be downloaded", expectedKind)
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

	ctx, cancel := context.WithTimeout(context.Background(), 35*time.Second)
	defer cancel()

	var (
		data []byte
		err  error
	)
	if expectedKind == mediaKindAudio {
		var audioMsg waE2E.AudioMessage
		if uErr := proto.Unmarshal(rec.ProtoBytes, &audioMsg); uErr != nil {
			call.err = fmt.Errorf("invalid audio metadata: %w", uErr)
			return nil, "", call.err
		}
		data, err = client.Download(ctx, &audioMsg)
	} else {
		var imgMsg waE2E.ImageMessage
		if uErr := proto.Unmarshal(rec.ProtoBytes, &imgMsg); uErr != nil {
			call.err = fmt.Errorf("invalid image metadata: %w", uErr)
			return nil, "", call.err
		}
		data, err = client.Download(ctx, &imgMsg)
	}

	if err != nil {
		logi("%s download failed chat=%s msg=%s err=%v", expectedKind, rec.ChatID, rec.MsgID, err)
		call.err = fmt.Errorf("download failed: %w", err)
		return nil, "", call.err
	}
	if len(data) == 0 {
		call.err = fmt.Errorf("empty %s payload", expectedKind)
		return nil, "", call.err
	}

	if expectedKind == mediaKindImage {
		detectedMime := http.DetectContentType(data)
		if strings.HasPrefix(detectedMime, "image/") {
			mime = detectedMime
		}
	}

	targetPath := b.mediaFilePathFor(rec.ChatID, rec.MsgID, expectedKind, mime)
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
		if len(rec.ThumbBytes) > 0 {
			w.Header().Set("Content-Type", "image/jpeg")
			w.Header().Set("Cache-Control", "private, max-age=86400")
			_, _ = w.Write(rec.ThumbBytes)
			return
		}
		if rec.FilePath != "" && rec.Kind != mediaKindAudio {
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

	mux.HandleFunc("/media/audio", func(w http.ResponseWriter, r *http.Request) {
		chatID := r.URL.Query().Get("chatId")
		msgID := r.URL.Query().Get("msgId")
		data, mime, err := b.getOrDownloadAudio(chatID, msgID)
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
