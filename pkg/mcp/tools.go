package mcp

import (
	"context"
	"errors"
	"fmt"

	"github.com/cloudreve/Cloudreve/v4/inventory/types"
	"github.com/cloudreve/Cloudreve/v4/pkg/serializer"
	"github.com/modelcontextprotocol/go-sdk/mcp"
)

const instructions = `Cloudreve file platform for the authenticated user.
Paths are cloudreve URIs: cloudreve://my, cloudreve://my/Documents, cloudreve://trash, cloudreve://shared_with_me.
A path without a scheme is treated as a path under cloudreve://my.
Call whoami first, then list_files or search_files to discover paths.
get_file is stat: it returns metadata and the current entity id. read_text (cat) reads small UTF-8 text and returns its entity.
write_text and upload_file accept expected_entity for optimistic concurrency; omit it only when overwriting intentionally.
On a version conflict (another editor or the desktop sync changed the file) call get_file for the new entity and retry explicitly.
File locks return a clear lock error; wait for the other editor/upload to finish rather than assuming the write succeeded.
list_versions shows retained versions; promote_version makes one current; delete_version removes an old retained version. download_file returns base64 for small files; download_url handles large/binary files.
delete_files moves items to the trash unless permanent is true.
Create tokens under Settings -> Agents or Connect -> MCP. A token may be read-only or scoped to specific folders; out-of-scope calls are refused.`

func registerTools(server *mcp.Server, store Store, principal Principal) {
	add(server, "whoami", "Return the authenticated user. Call this first to confirm identity and token scope.", true, false,
		func(ctx context.Context, _ *mcp.CallToolRequest, _ struct{}) (*mcp.CallToolResult, userInfo, error) {
			info, err := store.WhoAmI(ctx, principal)
			return nil, info, err
		})

	add(server, "storage_quota", "Return used and total storage for the authenticated user.", true, false,
		func(ctx context.Context, _ *mcp.CallToolRequest, _ struct{}) (*mcp.CallToolResult, quotaInfo, error) {
			if err := principal.allow(types.ScopeFilesRead); err != nil {
				return nil, quotaInfo{}, err
			}
			info, err := store.Quota(ctx, principal)
			return nil, info, err
		})

	add(server, "list_files", "List a directory the user can see (alias: ls). Returns files and folders with uri, size, updated_at and current entity id. Use page_token from pagination for the next page; defaults to cloudreve://my.", true, false,
		func(ctx context.Context, _ *mcp.CallToolRequest, in listInput) (*mcp.CallToolResult, listOutput, error) {
			if err := principal.allow(types.ScopeFilesRead); err != nil {
				return nil, listOutput{}, err
			}
			out, err := store.List(ctx, principal, in)
			return nil, out, err
		})

	add(server, "get_file", "Stat one file or folder (alias: stat). Returns uri, type, size, timestamps and the current entity id used as expected_entity for safe writes.", true, false,
		func(ctx context.Context, _ *mcp.CallToolRequest, in pathInput) (*mcp.CallToolResult, fileInfo, error) {
			if err := principal.allow(types.ScopeFilesRead); err != nil {
				return nil, fileInfo{}, err
			}
			info, err := store.Get(ctx, principal, in.URI)
			return nil, info, err
		})

	add(server, "search_files", "Search file and folder names under a directory (alias: find). Results are paginated like list_files.", true, false,
		func(ctx context.Context, _ *mcp.CallToolRequest, in searchInput) (*mcp.CallToolResult, listOutput, error) {
			if err := principal.allow(types.ScopeFilesRead); err != nil {
				return nil, listOutput{}, err
			}
			out, err := store.Search(ctx, principal, in)
			return nil, out, err
		})

	add(server, "search_full_text", "Search inside file contents. Requires the site's full-text index.", true, false,
		func(ctx context.Context, _ *mcp.CallToolRequest, in fullTextInput) (*mcp.CallToolResult, fullTextOutput, error) {
			if err := principal.allow(types.ScopeFilesRead); err != nil {
				return nil, fullTextOutput{}, err
			}
			out, err := store.SearchFullText(ctx, principal, in)
			return nil, out, err
		})

	add(server, "read_text", "Read (cat) a small UTF-8 text file up to 256 KiB. Returns the text plus the file metadata and entity id. Binary or larger files: use download_file or download_url. Safe to retry.", true, false,
		func(ctx context.Context, _ *mcp.CallToolRequest, in pathInput) (*mcp.CallToolResult, textOutput, error) {
			if err := principal.allow(types.ScopeFilesRead); err != nil {
				return nil, textOutput{}, err
			}
			out, err := store.ReadText(ctx, principal, in.URI)
			return nil, out, err
		})

	add(server, "download_file", "Download a file up to 256 KiB as base64 in the tool result (binary-safe). Returns file metadata and content_base64. For larger files use download_url.", true, false,
		func(ctx context.Context, _ *mcp.CallToolRequest, in pathInput) (*mcp.CallToolResult, binaryOutput, error) {
			if err := principal.allow(types.ScopeFilesRead); err != nil {
				return nil, binaryOutput{}, err
			}
			out, err := store.DownloadFile(ctx, principal, in.URI)
			return nil, out, err
		})

	add(server, "download_url", "Create a temporary download URL for a file of any size. Safe to retry; the URL is time-limited.", true, false,
		func(ctx context.Context, _ *mcp.CallToolRequest, in pathInput) (*mcp.CallToolResult, downloadInfo, error) {
			if err := principal.allow(types.ScopeFilesRead); err != nil {
				return nil, downloadInfo{}, err
			}
			info, err := store.DownloadURL(ctx, principal, in.URI)
			return nil, info, err
		})

	add(server, "create_folder", "Create a folder at the given URI (the URI includes the new folder name). Parent folders must exist. Fails with object exists if it already exists.", false, false,
		func(ctx context.Context, _ *mcp.CallToolRequest, in pathInput) (*mcp.CallToolResult, fileInfo, error) {
			if err := principal.allow(types.ScopeFilesWrite); err != nil {
				return nil, fileInfo{}, err
			}
			info, err := store.Create(ctx, principal, in.URI, true)
			return nil, info, err
		})

	add(server, "create_file", "Create an empty file at the given URI (the URI includes the new file name). Parent folders must exist. Fails with object exists if it already exists.", false, false,
		func(ctx context.Context, _ *mcp.CallToolRequest, in pathInput) (*mcp.CallToolResult, fileInfo, error) {
			if err := principal.allow(types.ScopeFilesWrite); err != nil {
				return nil, fileInfo{}, err
			}
			info, err := store.Create(ctx, principal, in.URI, false)
			return nil, info, err
		})

	add(server, "write_text", "Write UTF-8 text to a file, creating it or overwriting its contents (maximum 1 MiB). Pass expected_entity from get_file/read_text to reject concurrent edits with a version conflict instead of overwriting. On conflict re-read the file and retry. Not safe to blindly retry after a lock or version error.", false, true,
		func(ctx context.Context, _ *mcp.CallToolRequest, in writeInput) (*mcp.CallToolResult, fileInfo, error) {
			if err := principal.allow(types.ScopeFilesWrite); err != nil {
				return nil, fileInfo{}, err
			}
			info, err := store.WriteText(ctx, principal, in.URI, in.Content, in.ExpectedEntity)
			return nil, info, err
		})

	add(server, "upload_file", "Upload base64-encoded bytes to a file, creating it or replacing its contents (maximum 1 MiB decoded). Pass expected_entity from get_file to reject concurrent edits with a version conflict. Use the cloudreve CLI for larger files.", false, true,
		func(ctx context.Context, _ *mcp.CallToolRequest, in uploadInput) (*mcp.CallToolResult, fileInfo, error) {
			if err := principal.allow(types.ScopeFilesWrite); err != nil {
				return nil, fileInfo{}, err
			}
			info, err := store.UploadFile(ctx, principal, in)
			return nil, info, err
		})

	add(server, "list_versions", "List retained content versions of a file with their version ids, sizes, timestamps and which one is current. Use the id with promote_version.", true, false,
		func(ctx context.Context, _ *mcp.CallToolRequest, in pathInput) (*mcp.CallToolResult, versionList, error) {
			if err := principal.allow(types.ScopeFilesRead); err != nil {
				return nil, versionList{}, err
			}
			out, err := store.ListVersions(ctx, principal, in.URI)
			return nil, out, err
		})

	add(server, "promote_version", "Make a retained version current (restore version history). The file content changes for all viewers; get the version id from list_versions.", false, true,
		func(ctx context.Context, _ *mcp.CallToolRequest, in versionInput) (*mcp.CallToolResult, ack, error) {
			if err := principal.allow(types.ScopeFilesWrite); err != nil {
				return nil, ack{}, err
			}
			err := store.PromoteVersion(ctx, principal, in.URI, in.Version)
			return nil, ack{OK: err == nil}, err
		})

	add(server, "delete_version", "Permanently delete one retained version of a file (history cleanup). The current version cannot be deleted; promote another version first if needed.", false, true,
		func(ctx context.Context, _ *mcp.CallToolRequest, in versionInput) (*mcp.CallToolResult, ack, error) {
			if err := principal.allow(types.ScopeFilesWrite); err != nil {
				return nil, ack{}, err
			}
			err := store.DeleteVersion(ctx, principal, in.URI, in.Version)
			return nil, ack{OK: err == nil}, err
		})

	add(server, "rename_file", "Rename one file or folder. Name must not contain path separators; existing destination names fail with object exists.", false, false,
		func(ctx context.Context, _ *mcp.CallToolRequest, in renameInput) (*mcp.CallToolResult, fileInfo, error) {
			if err := principal.allow(types.ScopeFilesWrite); err != nil {
				return nil, fileInfo{}, err
			}
			info, err := store.Rename(ctx, principal, in.URI, in.NewName)
			return nil, info, err
		})

	add(server, "move_files", "Move files or folders into a destination directory (fails if a lock or name collision blocks it).", false, false,
		func(ctx context.Context, _ *mcp.CallToolRequest, in transferInput) (*mcp.CallToolResult, ack, error) {
			if err := principal.allow(types.ScopeFilesWrite); err != nil {
				return nil, ack{}, err
			}
			err := store.Transfer(ctx, principal, in.URIs, in.Destination, false)
			return nil, ack{OK: err == nil}, err
		})

	add(server, "copy_files", "Copy files or folders into a destination directory.", false, false,
		func(ctx context.Context, _ *mcp.CallToolRequest, in transferInput) (*mcp.CallToolResult, ack, error) {
			if err := principal.allow(types.ScopeFilesWrite); err != nil {
				return nil, ack{}, err
			}
			err := store.Transfer(ctx, principal, in.URIs, in.Destination, true)
			return nil, ack{OK: err == nil}, err
		})

	add(server, "delete_files", "Delete files or folders. Defaults to the trash; permanent=true skips the trash.", false, true,
		func(ctx context.Context, _ *mcp.CallToolRequest, in deleteInput) (*mcp.CallToolResult, ack, error) {
			if err := principal.allow(types.ScopeFilesWrite); err != nil {
				return nil, ack{}, err
			}
			err := store.Delete(ctx, principal, in.URIs, in.Permanent)
			return nil, ack{OK: err == nil}, err
		})

	add(server, "restore_files", "Restore files from the trash.", false, false,
		func(ctx context.Context, _ *mcp.CallToolRequest, in restoreInput) (*mcp.CallToolResult, ack, error) {
			if err := principal.allow(types.ScopeFilesWrite); err != nil {
				return nil, ack{}, err
			}
			err := store.Restore(ctx, principal, in.URIs)
			return nil, ack{OK: err == nil}, err
		})

	add(server, "empty_trash", "Permanently delete everything in the trash.", false, true,
		func(ctx context.Context, _ *mcp.CallToolRequest, _ struct{}) (*mcp.CallToolResult, ack, error) {
			if err := principal.allow(types.ScopeFilesWrite); err != nil {
				return nil, ack{}, err
			}
			err := store.EmptyTrash(ctx, principal)
			return nil, ack{OK: err == nil}, err
		})

	add(server, "list_shares", "List share links created by the authenticated user.", true, false,
		func(ctx context.Context, _ *mcp.CallToolRequest, in pageInput) (*mcp.CallToolResult, shareList, error) {
			if err := principal.allow(types.ScopeSharesRead); err != nil {
				return nil, shareList{}, err
			}
			out, err := store.ListShares(ctx, principal, in)
			return nil, out, err
		})

	add(server, "create_share", "Create a share link for one or more files. Returns the public URL and, for a private share, the password.", false, false,
		func(ctx context.Context, _ *mcp.CallToolRequest, in shareInput) (*mcp.CallToolResult, shareInfo, error) {
			if err := principal.allow(types.ScopeSharesWrite); err != nil {
				return nil, shareInfo{}, err
			}
			info, err := store.CreateShare(ctx, principal, in)
			return nil, info, err
		})

	add(server, "delete_shares", "Delete share links owned by the authenticated user.", false, true,
		func(ctx context.Context, _ *mcp.CallToolRequest, in idsInput) (*mcp.CallToolResult, ack, error) {
			if err := principal.allow(types.ScopeSharesWrite); err != nil {
				return nil, ack{}, err
			}
			err := store.DeleteShares(ctx, principal, in.IDs)
			return nil, ack{OK: err == nil}, err
		})
}

// explainError turns Cloudreve API error codes that agents commonly hit into
// actionable instructions so a conflict is never mistaken for a silent success.
func explainError(err error) error {
	if err == nil {
		return nil
	}
	var appErr serializer.AppError
	if errors.As(err, &appErr) {
		switch appErr.ErrCode() {
		case serializer.CodeStaleVersion:
			return fmt.Errorf("version conflict: the file changed since you read it. Call get_file to fetch the current entity, then retry with expected_entity. Original error: %v", err)
		case serializer.CodeLockConflict, serializer.CodeLockExpired:
			return fmt.Errorf("file is locked by another editor or upload session; wait for it to finish and retry, or list locks before force unlocking. Original error: %v", err)
		case serializer.CodeObjectExist:
			return fmt.Errorf("object already exists at that URI; choose another name or use write_text/upload_file to create a new version. Original error: %v", err)
		}
	}
	return err
}

func add[In, Out any](server *mcp.Server, name, description string, readOnly, destructive bool, handler mcp.ToolHandlerFor[In, Out]) {
	closed := false
	// Only empty_trash is safe to repeat: a second call finds an empty bin.
	idempotent := name == "empty_trash"
	wrapped := func(ctx context.Context, req *mcp.CallToolRequest, in In) (*mcp.CallToolResult, Out, error) {
		result, out, err := handler(ctx, req, in)
		return result, out, explainError(err)
	}
	mcp.AddTool(server, &mcp.Tool{
		Name:        name,
		Description: description,
		Annotations: &mcp.ToolAnnotations{
			ReadOnlyHint:    readOnly,
			DestructiveHint: &destructive,
			OpenWorldHint:   &closed,
			IdempotentHint:  idempotent,
		},
	}, wrapped)
}
