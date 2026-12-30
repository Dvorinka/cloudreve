package manager

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"strconv"
	"sync"
	"time"

	"github.com/cloudreve/Cloudreve/v4/application/dependency"
	"github.com/cloudreve/Cloudreve/v4/ent"
	"github.com/cloudreve/Cloudreve/v4/ent/task"
	"github.com/cloudreve/Cloudreve/v4/inventory"
	"github.com/cloudreve/Cloudreve/v4/inventory/types"
	"github.com/cloudreve/Cloudreve/v4/pkg/cluster"
	"github.com/cloudreve/Cloudreve/v4/pkg/filemanager/driver"
	"github.com/cloudreve/Cloudreve/v4/pkg/filemanager/fs"
	"github.com/cloudreve/Cloudreve/v4/pkg/filemanager/fs/dbfs"
	"github.com/cloudreve/Cloudreve/v4/pkg/logging"
	"github.com/cloudreve/Cloudreve/v4/pkg/queue"
	"github.com/cloudreve/Cloudreve/v4/pkg/serializer"
	"github.com/gofrs/uuid"
	"github.com/samber/lo"
)

type (
	UploadManagement interface {
		// CreateUploadSession creates a upload session for given upload request
		CreateUploadSession(ctx context.Context, req *fs.UploadRequest, opts ...fs.Option) (*fs.UploadCredential, error)
		// ConfirmUploadSession confirms whether upload session is valid for upload.
		ConfirmUploadSession(ctx context.Context, session *fs.UploadSession, chunkIndex int) (fs.File, error)
		// Upload uploads file data to storage
		Upload(ctx context.Context, req *fs.UploadRequest, policy *ent.StoragePolicy, session *fs.UploadSession) error
		// CompleteUpload completes upload session and returns file object
		CompleteUpload(ctx context.Context, session *fs.UploadSession) (fs.File, error)
		// CancelUploadSession cancels upload session
		CancelUploadSession(ctx context.Context, path *fs.URI, sessionID string) error
		// OnUploadFailed should be called when an unmanaged upload failed before complete.
		// It returns an error when cleanup could not be completed so node callers can
		// acknowledge the failure only after reconciliation succeeds.
		OnUploadFailed(ctx context.Context, session *fs.UploadSession) error
		// Similar to CompleteUpload, but does not create actual uplaod session in storage.
		PrepareUpload(ctx context.Context, req *fs.UploadRequest, opts ...fs.Option) (*fs.UploadSession, error)
		// PreValidateUpload pre-validates an upload request.
		PreValidateUpload(ctx context.Context, dst *fs.URI, files ...fs.PreValidateFile) error
		// MarkChunkUploaded atomically records the given chunk index as received on the
		// shared upload session and reports whether every chunk of the file has been
		// received. Callers must invoke CompleteUpload only when allReceived is true.
		// It is used to avoid triggering CompleteUpload prematurely when the client
		// uploads chunks concurrently and the last-indexed chunk arrives before some
		// earlier chunks are still in flight.
		MarkChunkUploaded(ctx context.Context, session *fs.UploadSession, chunkIndex int) (allReceived bool, err error)
		// MarkRangeUploaded atomically records the given byte range [offset, offset+length)
		// as received on the shared upload session and reports whether the whole file
		// is covered. Callers must invoke CompleteUpload only when allReceived is true.
		// It is used for arbitrary-range uploads (e.g. WebDAV Content-Range PUTs) where
		// chunks are addressed by byte offset rather than a fixed chunk index.
		MarkRangeUploaded(ctx context.Context, session *fs.UploadSession, offset, length int64) (allReceived bool, err error)
	}
)

// uploadSessionLocks holds per-session mutexes used to serialize chunk-progress
// bookkeeping. Entries are removed on every terminal path (CompleteUpload,
// CancelUploadSession, OnUploadFailed) to keep the map bounded to the number of
// in-flight upload sessions on this process.
var uploadSessionLocks sync.Map // map[string]*sync.Mutex

func lockUploadSession(sessionID string) *sync.Mutex {
	mu, _ := uploadSessionLocks.LoadOrStore(sessionID, &sync.Mutex{})
	return mu.(*sync.Mutex)
}

func releaseUploadSessionLock(sessionID string) {
	uploadSessionLocks.Delete(sessionID)
}

// expectedChunkCount returns the total number of chunks the client is expected
// to upload for the given session. An empty file still produces a single
// zero-byte chunk on the client side (see assets/.../utils/helper.ts::getChunks
// which falls back to `file.slice(0)` when no chunks are produced).
func expectedChunkCount(s *fs.UploadSession) int {
	if s == nil || s.Props == nil {
		return 1
	}
	if s.ChunkSize <= 0 || s.Props.Size == 0 {
		return 1
	}
	return int((s.Props.Size + s.ChunkSize - 1) / s.ChunkSize)
}

func (m *manager) PreValidateUpload(ctx context.Context, dst *fs.URI, files ...fs.PreValidateFile) error {
	return m.fs.PreValidateUpload(ctx, dst, files...)
}

func (m *manager) CreateUploadSession(ctx context.Context, req *fs.UploadRequest, opts ...fs.Option) (*fs.UploadCredential, error) {
	o := newOption()
	for _, opt := range opts {
		opt.Apply(o)
	}

	// Validate metadata
	if req.Props.Metadata != nil {
		if _, err := m.validateMetadata(ctx, lo.MapToSlice(req.Props.Metadata, func(key string, value string) fs.MetadataPatch {
			return fs.MetadataPatch{
				Key:   key,
				Value: value,
			}
		})...); err != nil {
			return nil, err
		}
	}

	uploadSession := o.UploadSession
	var (
		err error
	)

	if uploadSession == nil {
		// If upload session not specified, invoke DBFS to create one
		sessionID := uuid.Must(uuid.NewV4()).String()
		req.Props.UploadSessionID = sessionID
		ttl := m.settings.UploadSessionTTL(ctx)
		req.Props.ExpireAt = time.Now().Add(ttl)

		// Prepare for upload
		uploadSession, err = m.fs.PrepareUpload(ctx, req)
		if err != nil {
			return nil, fmt.Errorf("faield to prepare uplaod: %w", err)
		}
	}

	// Sessions injected externally (slave RPC path, stateless uploads) skip
	// PrepareUpload, so their required fields are validated here — a
	// malformed payload must return an error rather than panic below.
	if uploadSession.Props == nil || uploadSession.Props.Uri == nil ||
		uploadSession.Policy == nil || uploadSession.Policy.Settings == nil {
		return nil, serializer.NewError(serializer.CodeParamErr,
			"invalid upload session: missing props, uri, policy or policy settings", nil)
	}

	if uploadSession.Props.RapidUploaded {
		// File was materialized from an existing identical entity — no
		// storage credential or session cache is needed. Still queue the
		// same post-upload processing (media meta, full-text index) a
		// completed upload would get, since those are per-file.
		if !m.stateless {
			m.postProcessRapidUpload(ctx, uploadSession)
		}
		return &fs.UploadCredential{
			Uri:           uploadSession.Props.Uri.String(),
			StoragePolicy: uploadSession.Policy,
			Expires:       req.Props.ExpireAt.Unix(),
			RapidUploaded: true,
		}, nil
	}

	d, err := m.GetStorageDriver(ctx, m.CastStoragePolicyOnSlave(ctx, uploadSession.Policy))
	if err != nil {
		m.OnUploadFailed(ctx, uploadSession)
		return nil, err
	}

	uploadSession.ChunkSize = uploadSession.Policy.Settings.ChunkSize
	// Create upload credential for underlying storage driver
	credential := &fs.UploadCredential{}
	unrelayed := !uploadSession.Policy.Settings.Relay || m.stateless
	if unrelayed {
		credential, err = d.Token(ctx, uploadSession, req)
		if err != nil {
			m.OnUploadFailed(ctx, uploadSession)
			return nil, err
		}
	} else {
		// For relayed upload, we don't need to create credential
		uploadSession.ChunkSize = 0
		credential.ChunkSize = 0
		credential.EncryptMetadata = nil
		uploadSession.Props.ClientSideEncrypted = false
	}
	credential.SessionID = uploadSession.Props.UploadSessionID
	credential.Expires = req.Props.ExpireAt.Unix()
	credential.StoragePolicy = uploadSession.Policy
	credential.CallbackSecret = uploadSession.CallbackSecret
	credential.Uri = uploadSession.Props.Uri.String()
	credential.EncryptMetadata = uploadSession.EncryptMetadata
	if !unrelayed {
		credential.EncryptMetadata = nil
	}

	// If upload sentinel check is required, queue a check task
	if d.Capabilities().StaticFeatures.Enabled(int(driver.HandlerCapabilityUploadSentinelRequired)) {
		t, err := newUploadSentinelCheckTask(ctx, uploadSession)
		if err != nil {
			m.OnUploadFailed(ctx, uploadSession)
			return nil, fmt.Errorf("failed to create upload sentinel check task: %w", err)
		}

		if err := m.dep.EntityRecycleQueue(ctx).QueueTask(ctx, t); err != nil {
			m.OnUploadFailed(ctx, uploadSession)
			return nil, fmt.Errorf("failed to queue upload sentinel check task: %w", err)
		}

		uploadSession.SentinelTaskID = t.ID()
	}

	err = m.kv.Set(
		UploadSessionCachePrefix+req.Props.UploadSessionID,
		*uploadSession,
		max(1, int(req.Props.ExpireAt.Sub(time.Now()).Seconds())),
	)
	if err != nil {
		m.OnUploadFailed(ctx, uploadSession)
		return nil, err
	}

	return credential, nil
}

// postProcessRapidUpload resolves the linked entity's real storage policy
// driver (it may differ from the file's upload policy when dedup matched a
// cross-policy entity) and queues media-meta / full-text tasks.
func (m *manager) postProcessRapidUpload(ctx context.Context, session *fs.UploadSession) {
	file, err := m.fs.Get(ctx, session.Props.Uri, dbfs.WithFileEntities())
	if err != nil {
		m.l.Warning("Failed to load rapid-uploaded file for post-processing: %s", err)
		return
	}
	entity, found := lo.Find(file.Entities(), func(e fs.Entity) bool {
		return e.ID() == session.EntityID
	})
	if !found {
		m.l.Warning("Rapid-uploaded file %d missing entity %d", session.FileID, session.EntityID)
		return
	}
	_, d, err := m.getEntityPolicyDriver(ctx, entity, nil)
	if err != nil {
		m.l.Warning("Failed to resolve rapid-upload entity driver: %s", err)
		return
	}
	m.onNewEntityUploaded(ctx, session, d, file.OwnerID())
}

func (m *manager) ConfirmUploadSession(ctx context.Context, session *fs.UploadSession, chunkIndex int) (fs.File, error) {
	// Get placeholder file
	file, err := m.fs.Get(ctx, session.Props.Uri)
	if err != nil {
		return nil, fmt.Errorf("failed to get placeholder file: %w", err)
	}

	// Confirm locks on placeholder file
	if session.LockToken != "" {
		release, ls, err := m.fs.ConfirmLock(ctx, file, file.Uri(false), session.LockToken)
		if err != nil {
			return nil, fs.ErrLockExpired.WithError(err)
		}

		defer release()
		ctx = fs.LockSessionToContext(ctx, ls)
	}

	// Make sure this storage policy is OK to receive data from clients to Cloudreve server.
	if session.Policy.Type != types.PolicyTypeLocal && !session.Policy.Settings.Relay {
		return nil, serializer.NewError(serializer.CodePolicyNotAllowed, "", nil)
	}

	actualSizeStart := int64(chunkIndex) * session.ChunkSize
	if session.Policy.Settings.ChunkSize == 0 && chunkIndex > 0 {
		return nil, serializer.NewError(serializer.CodeInvalidChunkIndex, "Chunk index cannot be greater than 0", nil)
	}

	if actualSizeStart > 0 && actualSizeStart >= session.Props.Size {
		return nil, serializer.NewError(serializer.CodeInvalidChunkIndex, "Chunk offset cannot be greater than file size", nil)
	}

	return file, nil
}

func (m *manager) PrepareUpload(ctx context.Context, req *fs.UploadRequest, opts ...fs.Option) (*fs.UploadSession, error) {
	return m.fs.PrepareUpload(ctx, req, opts...)
}

func (m *manager) Upload(ctx context.Context, req *fs.UploadRequest, policy *ent.StoragePolicy, session *fs.UploadSession) error {
	d, err := m.GetStorageDriver(ctx, m.CastStoragePolicyOnSlave(ctx, policy))
	if err != nil {
		return err
	}

	if session != nil && session.EncryptMetadata != nil && !req.Props.ClientSideEncrypted {
		cryptor, err := m.dep.EncryptorFactory(ctx)(session.EncryptMetadata.Algorithm)
		if err != nil {
			return fmt.Errorf("failed to create cryptor: %w", err)
		}

		err = cryptor.LoadMetadata(ctx, session.EncryptMetadata)
		if err != nil {
			return fmt.Errorf("failed to load encrypt metadata: %w", err)
		}

		if err := cryptor.SetSource(req.File, req.Seeker, req.Props.Size, 0); err != nil {
			return fmt.Errorf("failed to set source: %w", err)
		}

		req.File = cryptor

		if req.Seeker != nil {
			req.Seeker = cryptor
		}
	}

	if err := d.Put(ctx, req); err != nil {
		return serializer.NewError(serializer.CodeIOFailed, "Failed to upload file", err)
	}

	return nil
}

func (m *manager) MarkChunkUploaded(ctx context.Context, session *fs.UploadSession, chunkIndex int) (bool, error) {
	if session == nil || session.Props == nil {
		return false, fmt.Errorf("invalid upload session")
	}

	sessionID := session.Props.UploadSessionID
	mu := lockUploadSession(sessionID)
	mu.Lock()
	defer mu.Unlock()

	// Reload the session from KV so we observe progress recorded by concurrent
	// chunk uploads for the same session. On slave nodes m.kv is the in-process
	// MemoStore, on master it is either MemoStore or RedisStore; both are read
	// through the same interface here.
	raw, ok := m.kv.Get(UploadSessionCachePrefix + sessionID)
	if !ok {
		// Session already completed or cancelled elsewhere. Nothing to do —
		// the caller must not trigger CompleteUpload again.
		return false, nil
	}
	fresh, ok := raw.(fs.UploadSession)
	if !ok {
		return false, fmt.Errorf("unexpected upload session type in KV")
	}
	if fresh.Completed {
		// A committed session is distinct from a merely fully-received one:
		// retries are acknowledged without re-running completion.
		session.Completed = true
		return false, nil
	}
	if fresh.ChunksReceived == nil {
		fresh.ChunksReceived = make(map[int]struct{})
	}

	// Idempotent add: recording the same chunk index twice is a no-op.
	fresh.ChunksReceived[chunkIndex] = struct{}{}

	ttl := max(1, int(time.Until(fresh.Props.ExpireAt).Seconds()))
	total := expectedChunkCount(&fresh)
	allReceived := len(fresh.ChunksReceived) >= total
	shouldFinalize := allReceived && !fresh.Finalizing
	if shouldFinalize {
		// Claim finalization so concurrent duplicate requests do not race
		// CompleteUpload; a failed completion clears this flag in CompleteUpload.
		fresh.Finalizing = true
	}

	// Persist the updated tracker unconditionally so retries, subsequent
	// chunks, and completion state survive across requests.
	if err := m.kv.Set(UploadSessionCachePrefix+sessionID, fresh, ttl); err != nil {
		return false, fmt.Errorf("failed to persist upload session progress: %w", err)
	}

	if shouldFinalize {
		session.ChunksReceived = fresh.ChunksReceived
		session.Finalizing = true
		return true, nil
	}
	if allReceived {
		// Another request is finalizing the same session; tell the caller
		// completion is still pending instead of reporting success early.
		session.ChunksReceived = fresh.ChunksReceived
		session.Finalizing = true
	}
	return false, nil
}

func (m *manager) cacheCompletedSession(session *fs.UploadSession) {
	if m.kv == nil || session == nil || session.Props == nil {
		return
	}
	sid := session.Props.UploadSessionID
	if sid == "" {
		return
	}
	marked := *session
	marked.Completed = true
	marked.Finalizing = false
	marked.ChunksReceived = nil
	marked.RangesReceived = nil
	ttl := 3600
	if !marked.Props.ExpireAt.IsZero() {
		ttl = max(1, int(time.Until(marked.Props.ExpireAt).Seconds()))
	}
	_ = m.kv.Set(UploadSessionCachePrefix+sid, marked, ttl)
}

func (m *manager) clearFinalizingSession(session *fs.UploadSession) {
	if m.kv == nil || session == nil || session.Props == nil {
		return
	}
	sid := session.Props.UploadSessionID
	if sid == "" {
		return
	}
	raw, ok := m.kv.Get(UploadSessionCachePrefix + sid)
	if !ok {
		return
	}
	fresh, ok := raw.(fs.UploadSession)
	if !ok || fresh.Completed {
		return
	}
	fresh.Finalizing = false
	ttl := max(1, int(time.Until(fresh.Props.ExpireAt).Seconds()))
	_ = m.kv.Set(UploadSessionCachePrefix+sid, fresh, ttl)
}

// mergeByteRanges inserts [start,end) into the sorted interval list and
// coalesces overlapping or adjacent intervals.
func mergeByteRanges(ranges [][2]int64, start, end int64) [][2]int64 {
	res := make([][2]int64, 0, len(ranges)+1)
	inserted := false
	for _, r := range ranges {
		if r[1] < start {
			res = append(res, r)
			continue
		}
		if r[0] > end {
			if !inserted {
				res = append(res, [2]int64{start, end})
				inserted = true
			}
			res = append(res, r)
			continue
		}
		// Overlapping or adjacent — extend the pending interval.
		if r[0] < start {
			start = r[0]
		}
		if r[1] > end {
			end = r[1]
		}
	}
	if !inserted {
		res = append(res, [2]int64{start, end})
	}
	return res
}

// rangesCoverFull reports whether merged intervals cover [0,total).
func rangesCoverFull(ranges [][2]int64, total int64) bool {
	return len(ranges) == 1 && ranges[0][0] <= 0 && ranges[0][1] >= total
}

func (m *manager) MarkRangeUploaded(ctx context.Context, session *fs.UploadSession, offset, length int64) (bool, error) {
	if session == nil || session.Props == nil || length < 0 || offset < 0 {
		return false, fmt.Errorf("invalid upload session or range")
	}

	sessionID := session.Props.UploadSessionID
	mu := lockUploadSession(sessionID)
	mu.Lock()
	defer mu.Unlock()

	raw, ok := m.kv.Get(UploadSessionCachePrefix + sessionID)
	if !ok {
		// Session already completed or cancelled elsewhere.
		return false, nil
	}
	fresh, ok := raw.(fs.UploadSession)
	if !ok {
		return false, fmt.Errorf("unexpected upload session type in KV")
	}
	if fresh.Completed {
		session.Completed = true
		return false, nil
	}

	fresh.RangesReceived = mergeByteRanges(fresh.RangesReceived, offset, offset+length)

	ttl := max(1, int(time.Until(fresh.Props.ExpireAt).Seconds()))
	shouldFinalize := rangesCoverFull(fresh.RangesReceived, fresh.Props.Size) && !fresh.Finalizing
	if shouldFinalize {
		fresh.Finalizing = true
	}
	if err := m.kv.Set(UploadSessionCachePrefix+sessionID, fresh, ttl); err != nil {
		return false, fmt.Errorf("failed to persist upload session progress: %w", err)
	}

	if shouldFinalize {
		session.RangesReceived = fresh.RangesReceived
		session.Finalizing = true
		return true, nil
	}
	if rangesCoverFull(fresh.RangesReceived, fresh.Props.Size) {
		session.RangesReceived = fresh.RangesReceived
		session.Finalizing = true
	}
	return false, nil
}

func (m *manager) CancelUploadSession(ctx context.Context, path *fs.URI, sessionID string) error {
	// Get upload session
	var session *fs.UploadSession
	sessionRaw, ok := m.kv.Get(UploadSessionCachePrefix + sessionID)
	if ok {
		sessionTyped := sessionRaw.(fs.UploadSession)
		session = &sessionTyped
	}
	if session != nil && session.Completed {
		// Finalized uploads must not be cancelled or cleaned up by late
		// cancellation requests.
		return nil
	}

	var (
		staleEntities []fs.Entity
		indexDiff     *fs.IndexDiff
		err           error
	)

	if !m.stateless {
		staleEntities, indexDiff, err = m.fs.CancelUploadSession(ctx, path, sessionID, session)
		if err != nil {
			return err
		}

		m.l.Debug("New stale entities: %v", staleEntities)
	}

	if session != nil {
		ctx = context.WithValue(ctx, cluster.SlaveNodeIDCtx{}, strconv.Itoa(session.Policy.NodeID))
		d, err := m.GetStorageDriver(ctx, m.CastStoragePolicyOnSlave(ctx, session.Policy))
		if err != nil {
			return fmt.Errorf("failed to get storage driver: %w", err)
		}

		if m.stateless {
			if _, err = d.Delete(ctx, session.Props.SavePath); err != nil {
				return fmt.Errorf("failed to delete file: %w", err)
			}
		} else {
			if err = d.CancelToken(ctx, session); err != nil {
				return fmt.Errorf("failed to cancel upload session: %w", err)
			}
		}

		m.kv.Delete(UploadSessionCachePrefix, session.Props.UploadSessionID)
		releaseUploadSessionLock(session.Props.UploadSessionID)
	}

	// Delete stale entities
	if len(staleEntities) > 0 {
		t, err := newExplicitEntityRecycleTask(ctx, lo.Map(staleEntities, func(entity fs.Entity, index int) int {
			return entity.ID()
		}))
		if err != nil {
			return fmt.Errorf("failed to create explicit entity recycle task: %w", err)
		}

		if err := m.dep.EntityRecycleQueue(ctx).QueueTask(ctx, t); err != nil {
			return fmt.Errorf("failed to queue explicit entity recycle task: %w", err)
		}
	}

	// Process index diff
	if indexDiff != nil {
		m.processIndexDiff(ctx, indexDiff)
	}

	return nil
}

func (m *manager) CompleteUpload(ctx context.Context, session *fs.UploadSession) (fs.File, error) {
	if session == nil {
		return nil, fmt.Errorf("invalid upload session")
	}
	if session.Completed {
		return nil, nil
	}
	d, err := m.GetStorageDriver(ctx, m.CastStoragePolicyOnSlave(ctx, session.Policy))
	if err != nil {
		return nil, err
	}

	if err := d.CompleteUpload(ctx, session); err != nil {
		m.clearFinalizingSession(session)
		return nil, err
	}

	var (
		file    fs.File
		ownerId int
	)
	if m.fs != nil {
		file, err = m.fs.CompleteUpload(ctx, session)
		if err != nil {
			if session.Committed {
				// The inventory transaction committed; only post-commit steps
				// (unlock/read-back) failed. Finalize bookkeeping and never let
				// the caller treat the new file as a failed placeholder.
				m.finishCommittedUpload(ctx, session, d, session.UID)
				return nil, fmt.Errorf("failed to finalize committed upload: %w", err)
			}
			m.clearFinalizingSession(session)
			return nil, fmt.Errorf("failed to complete upload: %w", err)
		}

		ownerId = file.OwnerID()
	}

	m.finishCommittedUpload(ctx, session, d, ownerId)
	return file, nil
}

func (m *manager) finishCommittedUpload(ctx context.Context, session *fs.UploadSession, d driver.Handler, ownerId int) {
	ctx = context.WithoutCancel(ctx)
	if session.SentinelTaskID > 0 {
		// Cancel sentinel check task
		m.l.Debug("Cancel upload sentinel check task [%d].", session.SentinelTaskID)
		if err := m.dep.TaskClient().SetCompleteByID(ctx, session.SentinelTaskID); err != nil {
			m.l.Warning("Failed to set upload sentinel check task [%d] to complete: %s", session.SentinelTaskID, err)
		}
	}

	m.onNewEntityUploaded(ctx, session, d, ownerId)
	// Keep a compact completed marker until the session expires so retries
	// are idempotent and distinguishable from an uncommitted session.
	m.cacheCompletedSession(session)
	releaseUploadSessionLock(session.Props.UploadSessionID)
}

func (m *manager) Update(ctx context.Context, req *fs.UploadRequest, opts ...fs.Option) (fs.File, error) {
	o := newOption()
	for _, opt := range opts {
		opt.Apply(o)
	}
	entityType := types.EntityTypeVersion
	if o.EntityType != nil {
		entityType = *o.EntityType
	}

	req.Props.EntityType = &entityType
	if o.EntityTypeNil {
		req.Props.EntityType = nil
	}

	req.Props.UploadSessionID = uuid.Must(uuid.NewV4()).String()
	// Sever side supported encryption algorithms
	req.Props.EncryptionSupported = []types.Cipher{types.CipherAES256CTR}

	if m.stateless {
		return m.updateStateless(ctx, req, o)
	}

	// Prepare for upload
	uploadSession, err := m.fs.PrepareUpload(ctx, req)
	if err != nil {
		return nil, fmt.Errorf("faield to prepare uplaod: %w", err)
	}

	if err := m.Upload(ctx, req, uploadSession.Policy, uploadSession); err != nil {
		_ = m.OnUploadFailed(ctx, uploadSession)
		return nil, fmt.Errorf("failed to upload new entity: %w", err)
	}

	file, err := m.CompleteUpload(ctx, uploadSession)
	if err != nil {
		if !uploadSession.Committed {
			_ = m.OnUploadFailed(ctx, uploadSession)
		}
		return nil, fmt.Errorf("failed to complete update: %w", err)
	}

	return file, nil
}

// uploadSessionOwnsPendingEntity verifies, from current database state, that
// the file and entity still belong to this uncommitted upload session. Once a
// session commits, the entity's upload_session_id is cleared; cleanup must
// leave that committed file/entity alone.
func (m *manager) uploadSessionOwnsPendingEntity(ctx context.Context, session *fs.UploadSession) bool {
	if session == nil || session.Props == nil || session.Props.Uri == nil || m.fs == nil {
		return false
	}
	sid := session.Props.UploadSessionID
	if sid == "" {
		return false
	}
	file, err := m.fs.Get(ctx, session.Props.Uri, dbfs.WithFileEntities())
	if err != nil {
		return false
	}
	if file.ID() != session.FileID {
		return false
	}
	for _, entity := range file.Entities() {
		if entity.ID() != session.EntityID || entity.ID() == file.PrimaryEntityID() {
			continue
		}
		if es := entity.UploadSessionID(); es != nil && es.String() == sid {
			return true
		}
	}
	return false
}

func (m *manager) OnUploadFailed(ctx context.Context, session *fs.UploadSession) error {
	ctx = context.WithoutCancel(ctx)
	if session != nil && session.Props != nil {
		defer releaseUploadSessionLock(session.Props.UploadSessionID)
	}
	if session == nil || session.Props == nil {
		return nil
	}
	if session.Committed {
		// Already committed; never delete or version-control a committed file.
		return nil
	}
	var cleanupErrs []error
	if !m.stateless {
		if !m.uploadSessionOwnsPendingEntity(ctx, session) {
			m.l.Warning("OnUploadFailed skipped cleanup: session %s no longer owns placeholder file %d entity %d",
				session.Props.UploadSessionID, session.FileID, session.EntityID)
			return nil
		}
		if session.LockToken != "" {
			if err := m.Unlock(ctx, session.LockToken); err != nil {
				m.l.Warning("OnUploadFailed hook failed to unlock: %s", err)
				cleanupErrs = append(cleanupErrs, err)
			}
		}

		if session.NewFileCreated {
			if err := m.Delete(ctx, []*fs.URI{session.Props.Uri}, fs.WithSysSkipSoftDelete(true)); err != nil {
				m.l.Warning("OnUploadFailed hook failed to delete file: %s", err)
				cleanupErrs = append(cleanupErrs, err)
			}
		} else if !session.Importing {
			if _, err := m.fs.VersionControl(ctx, session.Props.Uri, session.EntityID, true); err != nil {
				m.l.Warning("OnUploadFailed hook failed to version control: %s", err)
				cleanupErrs = append(cleanupErrs, err)
			}
		}
		return errors.Join(cleanupErrs...)
	}

	d, err := m.GetStorageDriver(ctx, m.CastStoragePolicyOnSlave(ctx, session.Policy))
	if err != nil {
		m.l.Warning("OnUploadFailed hook failed: %s", err)
		return err
	}

	if failed, err := d.Delete(ctx, session.Props.SavePath); err != nil {
		m.l.Warning("OnUploadFailed hook failed to remove uploaded file: %s, failed file: %v", err, failed)
		return err
	}
	return nil
}

// similar to Update, but expected to be executed on slave node.
func (m *manager) updateStateless(ctx context.Context, req *fs.UploadRequest, o *fs.FsOption) (fs.File, error) {
	// Prepare for upload
	res, err := o.Node.PrepareUpload(ctx, &fs.StatelessPrepareUploadService{
		UploadRequest: req,
		UserID:        o.StatelessUserID,
	})
	if err != nil {
		return nil, fmt.Errorf("faield to prepare uplaod: %w", err)
	}
	// A successful upstream call may still return a response with nil Req or
	// Session, observed when the master returned 502 mid-prepare (#3441) and
	// crashed the slave on the next attribute access.
	if res == nil || res.Req == nil || res.Session == nil {
		return nil, fmt.Errorf("stateless prepare upload returned an incomplete response")
	}

	req.Props = res.Req.Props
	if err := m.Upload(ctx, req, res.Session.Policy, res.Session); err != nil {
		if err := o.Node.OnUploadFailed(ctx, &fs.StatelessOnUploadFailedService{
			UploadSession: res.Session,
			UserID:        o.StatelessUserID,
		}); err != nil {
			m.l.Warning("Failed to call stateless OnUploadFailed: %s", err)
		}
		return nil, fmt.Errorf("failed to upload new entity: %w", err)
	}

	err = o.Node.CompleteUpload(ctx, &fs.StatelessCompleteUploadService{
		UploadSession: res.Session,
		UserID:        o.StatelessUserID,
	})
	if err != nil {
		if err := o.Node.OnUploadFailed(ctx, &fs.StatelessOnUploadFailedService{
			UploadSession: res.Session,
			UserID:        o.StatelessUserID,
		}); err != nil {
			m.l.Warning("Failed to call stateless OnUploadFailed: %s", err)
		}
		return nil, fmt.Errorf("failed to complete update: %w", err)
	}

	return nil, nil
}

func (m *manager) onNewEntityUploaded(ctx context.Context, session *fs.UploadSession, d driver.Handler, owner int) {
	if !m.stateless {
		// Submit media meta task for new entity
		m.mediaMetaForNewEntity(ctx, session, d)
		// Submit full text index task for new entity
		m.fullTextIndexForNewEntity(ctx, session, owner)
	}
}

// Upload sentinel check task is used for compliant storage policy (COS, S3...), it will delete the marked entity.
// It is expected to be queued after upload session is created, and canceled after upload callback is completed.
// If this task is executed, it means the upload callback does not complete in time.
type (
	UploadSentinelCheckTask struct {
		*queue.DBTask
	}
	UploadSentinelCheckTaskState struct {
		Session *fs.UploadSession `json:"session"`
	}
)

const (
	uploadSentinelCheckMargin = 5 * time.Minute
)

func init() {
	queue.RegisterResumableTaskFactory(queue.UploadSentinelCheckTaskType, NewUploadSentinelCheckTaskFromModel)
}

func NewUploadSentinelCheckTaskFromModel(task *ent.Task) queue.Task {
	return &UploadSentinelCheckTask{
		DBTask: &queue.DBTask{
			Task: task,
		},
	}
}

func newUploadSentinelCheckTask(ctx context.Context, uploadSession *fs.UploadSession) (*ExplicitEntityRecycleTask, error) {
	state := &UploadSentinelCheckTaskState{
		Session: uploadSession,
	}
	stateBytes, err := json.Marshal(state)
	if err != nil {
		return nil, fmt.Errorf("failed to marshal state: %w", err)
	}

	resumeAfter := uploadSession.Props.ExpireAt.Add(uploadSentinelCheckMargin)
	t := &ExplicitEntityRecycleTask{
		DBTask: &queue.DBTask{
			Task: &ent.Task{
				Type:          queue.UploadSentinelCheckTaskType,
				CorrelationID: logging.CorrelationID(ctx),
				PrivateState:  string(stateBytes),
				PublicState: &types.TaskPublicState{
					ResumeTime: resumeAfter.Unix(),
				},
			},
			DirectOwner: inventory.UserFromContext(ctx),
		},
	}
	return t, nil
}

func (m *UploadSentinelCheckTask) Do(ctx context.Context) (task.Status, error) {
	dep := dependency.FromContext(ctx)
	taskClient := dep.TaskClient()
	l := dep.Logger()
	fm := NewFileManager(dep, inventory.UserFromContext(ctx)).(*manager)

	// Check if sentinel is canceled due to callback complete
	t, err := taskClient.GetTaskByID(ctx, m.ID())
	if err != nil {
		return task.StatusError, fmt.Errorf("failed to get task by ID: %w", err)
	}

	if t.Status == task.StatusCompleted {
		l.Info("Upload sentinel check task [%d] is canceled due to callback complete.", m.ID())
		return task.StatusCompleted, nil
	}

	// unmarshal state
	state := &UploadSentinelCheckTaskState{}
	if err := json.Unmarshal([]byte(m.State()), state); err != nil {
		return task.StatusError, fmt.Errorf("failed to unmarshal state: %w", err)
	}

	l.Info("Upload sentinel check triggered, clean up stale place holder entity [%d].", state.Session.EntityID)
	entity, err := fm.fs.GetEntity(ctx, state.Session.EntityID)
	if err != nil {
		l.Debug("Failed to get entity [%d]: %s, skip sentinel check.", state.Session.EntityID, err)
		return task.StatusCompleted, nil
	}

	_, d, err := fm.getEntityPolicyDriver(ctx, entity, nil)
	if err != nil {
		l.Debug("Failed to get storage driver for entity [%d]: %s", state.Session.EntityID, err)
		return task.StatusError, err
	}

	_, err = d.Delete(ctx, entity.Source())
	if err != nil {
		l.Debug("Failed to delete entity source [%d]: %s", state.Session.EntityID, err)
		return task.StatusError, err
	}

	if err := d.CancelToken(ctx, state.Session); err != nil {
		l.Debug("Failed to cancel token [%d]: %s", state.Session.EntityID, err)
	}

	return task.StatusCompleted, nil
}
