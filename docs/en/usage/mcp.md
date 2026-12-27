# Agents (MCP) {#agents-mcp}

Cloudreve speaks the Model Context Protocol so an agent such as Cursor can use the signed-in user's files. The endpoint is stateless streamable HTTP:

```
POST /api/v4/mcp
```

Send `Authorization: Bearer <token>` and an `Accept` header that includes both `application/json` and `text/event-stream`.

## Create a token {#create-a-token}

Open **Settings → Agents** or **Connect → MCP**, then choose **Create agent token**. Copy the secret when it appears. It is not shown again.

Each person can hold 10 tokens. When creating one you pick a lifetime (up to never expires), an access level (read files, read & write files, or files and shares), and optionally restrict it to a folder. Tokens only work on the MCP endpoint. Edit a token to change its expiry or limits, revoke it on the same page, or change the account password, and it stops working immediately. The page also copies a client config:

```json
{
  "mcpServers": {
    "cloudreve": {
      "type": "http",
      "url": "https://your-site.example/api/v4/mcp",
      "headers": { "Authorization": "Bearer TOKEN" }
    }
  }
}
```

Use the site origin you actually open in the browser. In local development that is the Vite origin (`http://localhost:5173`), which proxies `/api` to Cloudreve.

A token acts as that user: it can read, change, and share their files. Treat it like a password.

An ordinary login token from `POST /api/v4/session/token` also works, and it expires on the site's access-token lifetime (one hour by default). OAuth tokens must include `Files.Read` or `Files.Write` for file tools, and `Shares.Read` or `Shares.Write` for share tools. Write includes read. Creating an agent token from an OAuth client requires both write scopes.

## Paths {#paths}

Tools take Cloudreve URIs:

- `cloudreve://my` and `cloudreve://my/Documents` — My Files
- `cloudreve://trash` — trash
- `cloudreve://shared_with_me` — files shared with the user

A path with no scheme, such as `/Documents`, is read as a path under `cloudreve://my`.

## Tools {#tools}

| Tool | What it does |
| --- | --- |
| `whoami` | The authenticated user |
| `storage_quota` | Used and total storage |
| `list_files` | List a directory (returns `entity` for each file) |
| `get_file` | Stat one file or folder, including its current `entity` |
| `search_files` | Search names under a directory |
| `search_full_text` | Search file contents when the site index is enabled |
| `read_text` | Read (cat) a UTF-8 file up to 256 KiB; returns content and `entity` |
| `download_file` | Download a file up to 256 KiB as base64 in the tool result |
| `download_url` | A temporary download URL for any size |
| `create_folder` | Create a folder; the URI includes the new name |
| `create_file` | Create an empty file; the URI includes the new name |
| `write_text` | Write UTF-8 text up to 1 MiB; optional `expected_entity` precondition |
| `upload_file` | Upload base64 bytes up to 1 MiB; optional `expected_entity` precondition |
| `list_versions` | List retained content versions with ids and which is current |
| `promote_version` | Make a retained version current |
| `delete_version` | Permanently delete one retained version (not the current one) |
| `rename_file` | Rename one file or folder |
| `move_files` | Move into a directory |
| `copy_files` | Copy into a directory |
| `delete_files` | Move to the trash, or delete permanently when `permanent` is true |
| `restore_files` | Restore from the trash |
| `empty_trash` | Permanently delete the trash |
| `list_shares` | Share links created by the user |
| `create_share` | Create a share link; a private share also returns its password |
| `delete_shares` | Delete share links; ids come from `create_share` and `list_shares` |

Call `whoami` first. `read_text` and `write_text` only handle small UTF-8 files. Use
`download_file` or `download_url` for larger or binary files, and `upload_file` for small binary
files. Every file response includes `entity`; pass it as `expected_entity` to `write_text` or
`upload_file` so a concurrent edit fails with a clear version conflict. After a conflict, call
`get_file` again, review the new contents, and retry explicitly. Lock conflicts identify the
locked file instead of silently dropping the write.

## Agent workflow examples {#examples}

1. Inspect before editing:

```
get_file  {"uri":"cloudreve://my/Documents/notes.md"}
read_text {"uri":"cloudreve://my/Documents/notes.md"}
```

2. Preconditioned edit (fails if another editor or the desktop sync changed the file):

```
write_text {
  "uri": "cloudreve://my/Documents/notes.md",
  "content": "# Updated notes",
  "expected_entity": "<entity from get_file/read_text>"
}
```

3. Create or replace a small binary file:

```
upload_file {
  "uri": "cloudreve://my/assets/logo.png",
  "content_base64": "iVBORw0KGgo...",
  "mime_type": "image/png",
  "expected_entity": "<entity from get_file, if replacing>"
}
```

4. Recover or remove a retained version:

```
list_versions  {"uri":"cloudreve://my/Documents/notes.md"}
promote_version {"uri":"cloudreve://my/Documents/notes.md","version":"<id>"}
delete_version  {"uri":"cloudreve://my/Documents/notes.md","version":"<old id>"}
```

5. Discover content: `list_files` for a directory, `get_file` (stat) for one path,
`search_files` for names, `search_full_text` for indexed contents.
