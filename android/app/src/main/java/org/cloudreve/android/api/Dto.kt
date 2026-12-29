package org.cloudreve.android.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ApiResponse<T>(
    val code: Int = 0,
    val msg: String = "",
    val data: T? = null,
)

@Serializable
data class Token(
    @SerialName("access_token") val accessToken: String = "",
    @SerialName("refresh_token") val refreshToken: String = "",
    @SerialName("access_expires") val accessExpires: String = "",
    @SerialName("refresh_expires") val refreshExpires: String = "",
)

@Serializable
data class User(
    val id: String = "",
    val email: String = "",
    val nickname: String = "",
    @SerialName("user_name") val userName: String = "",
    val status: String = "",
    val avatar: String = "",
)

@Serializable
data class LoginResponse(
    val user: User = User(),
    val token: Token = Token(),
)

@Serializable
data class PasswordLoginRequest(
    val email: String,
    val password: String,
)

@Serializable
data class OtpLoginRequest(
    val otp: String,
    @SerialName("session_id") val sessionId: String,
)

@Serializable
data class RefreshTokenRequest(
    @SerialName("refresh_token") val refreshToken: String,
)

@Serializable
data class RefreshTokenResponse(
    @SerialName("access_token") val accessToken: String = "",
    @SerialName("refresh_token") val refreshToken: String = "",
    @SerialName("access_expires") val accessExpires: String = "",
    @SerialName("refresh_expires") val refreshExpires: String = "",
)

@Serializable
data class FileEntityVersion(
    val id: String = "",
    val size: Long = 0L,
    val type: Int = 0,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("storage_policy") val storagePolicy: StoragePolicy? = null,
    @SerialName("created_by") val createdBy: User? = null,
)

@Serializable
data class ExtendedFileInfo(
    @SerialName("storage_policy") val storagePolicy: StoragePolicy? = null,
    @SerialName("storage_used") val storageUsed: Long = 0L,
    val shares: List<ShareItem> = emptyList(),
    val entities: List<FileEntityVersion> = emptyList(),
)

@Serializable
data class FileObject(
    val type: Int = 0,
    val id: String = "",
    val name: String = "",
    val permission: String? = null,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
    val size: Long = 0,
    val metadata: Map<String, String>? = null,
    val path: String = "",
    val shared: Boolean? = null,
    @SerialName("primary_entity") val primaryEntity: String = "",
    @SerialName("extended_info") val extendedInfo: ExtendedFileInfo? = null,
) {
    val isFolder: Boolean get() = type == 1

    val mayHaveThumbnail: Boolean
        get() = !isFolder && metadata?.containsKey(METADATA_THUMB_DISABLED) != true

    val restoreUri: String? get() = metadata?.get(METADATA_RESTORE_URI)

    companion object {
        const val METADATA_THUMB_DISABLED = "thumb:disabled"
        const val METADATA_ICON_COLOR = "customize:icon_color"
        const val METADATA_RESTORE_URI = "sys:restore_uri"
    }
}

@Serializable
data class Pagination(
    @SerialName("next_token") val nextToken: String? = null,
    @SerialName("page_size") val pageSize: Int = 0,
    @SerialName("is_cursor") val isCursor: Boolean = false,
)

@Serializable
data class ListFileResponse(
    val files: List<FileObject> = emptyList(),
    val pagination: Pagination = Pagination(),
    @SerialName("storage_policy") val storagePolicy: StoragePolicy? = null,
    val parent: FileObject? = null,
    val view: FolderView? = null,
    @SerialName("view_sync") val viewSync: Boolean = false,
)

@Serializable
data class FolderView(
    val view: String? = null,
    val order: String? = null,
    @SerialName("order_direction") val direction: String? = null,
    val reset: Boolean = false,
)

@Serializable
data class PatchViewRequest(val uri: String, val fields: FolderView)

@Serializable
data class StoragePolicy(
    val id: String = "",
    val name: String = "",
    val type: String = "",
)

@Serializable
data class FileUrlRequest(
    val uris: List<String>,
    val download: Boolean = false,
    val archive: Boolean = false,
)

@Serializable
data class CapacityResponse(
    val used: Long = 0,
    val total: Long = 0,
)

@Serializable
data class FileUrlResponse(
    val urls: List<FileUrl> = emptyList(),
)

@Serializable
data class FileUrl(
    val url: String = "",
)

@Serializable
data class CreateFileRequest(
    val uri: String,
    val type: String,
    @SerialName("err_on_conflict") val errOnConflict: Boolean = false,
)

@Serializable
data class MetadataPatch(val key: String, val value: String, val remove: Boolean)

@Serializable
data class PatchMetadataRequest(val uris: List<String>, val patches: List<MetadataPatch>)

@Serializable
data class RenameFileRequest(
    val uri: String,
    @SerialName("new_name") val newName: String,
)

@Serializable
data class MoveFileRequest(
    val uris: List<String>,
    val dst: String,
    val copy: Boolean = false,
)

@Serializable
data class DeleteFileRequest(
    val uris: List<String>,
    val unlink: Boolean = false,
    @SerialName("skip_soft_delete") val skipSoftDelete: Boolean = false,
)

@Serializable
data class RestoreFileRequest(val uris: List<String>)

@Serializable
data class VersionActionRequest(
    val uri: String,
    val version: String,
)

@Serializable
data class ArchivedEntry(
    val name: String = "",
    val size: Long = 0L,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("is_directory") val isDirectory: Boolean = false,
)

@Serializable
data class ArchiveListResponse(
    val files: List<ArchivedEntry> = emptyList(),
)

@Serializable
data class ArchiveWorkflowRequest(
    val src: List<String>,
    val dst: String,
    val encoding: String = "",
    val password: String = "",
)

@Serializable
data class RemoteDownloadRequest(
    val src: List<String>,
    val dst: String,
    @SerialName("file_name") val fileName: String = "",
)

@Serializable
data class ViewerSessionRequest(
    val uri: String,
    val version: String = "",
    @SerialName("viewer_id") val viewerId: String,
    @SerialName("preferred_action") val preferredAction: String = "view",
)

@Serializable
data class ViewerInfo(
    val id: String = "",
    val name: String = "",
    val type: String = "",
    val exts: List<String> = emptyList(),
)

@Serializable
data class ViewerGroupInfo(
    val viewers: List<ViewerInfo> = emptyList(),
)

@Serializable
data class ExplorerSiteConfig(
    @SerialName("file_viewers") val fileViewers: List<ViewerGroupInfo> = emptyList(),
)

@Serializable
data class ViewerSessionResponse(
    @SerialName("wopi_src") val wopiSrc: String = "",
)

@Serializable
data class CreateUploadSessionRequest(
    val uri: String,
    val size: Long,
    @SerialName("last_modified") val lastModified: Long = 0,
    @SerialName("mime_type") val mimeType: String = "",
    @SerialName("policy_id") val policyId: String = "",
    @SerialName("entity_type") val entityType: String = "",
    val previous: String = "",
    val hash: String = "",
)

@Serializable
data class UploadSessionResponse(
    @SerialName("session_id") val sessionId: String = "",
    @SerialName("upload_id") val uploadId: String = "",
    @SerialName("chunk_size") val chunkSize: Long = 0,
    val expires: Long = 0,
    @SerialName("upload_urls") val uploadUrls: List<String>? = null,
    @SerialName("completeURL") val completeUrl: String = "",
    val uri: String = "",
    @SerialName("storage_policy") val storagePolicy: StoragePolicy? = null,
    @SerialName("callback_secret") val callbackSecret: String = "",
    @SerialName("rapid_uploaded") val rapidUploaded: Boolean = false,
)

@Serializable
data class ThumbResponse(
    val url: String = "",
    val expires: String? = null,
)

@Serializable
data class ShareCreateRequest(
    val uri: String? = null,
    val uris: List<String>? = null,
    val downloads: Int = 0,
    @SerialName("is_private") val isPrivate: Boolean = false,
    val password: String = "",
    val expire: Int = 0,
    @SerialName("share_view") val shareView: Boolean = false,
    @SerialName("show_readme") val showReadme: Boolean = false,
    @SerialName("hide_readme") val hideReadme: Boolean = false,
    @SerialName("allow_upload") val allowUpload: Boolean = false,
    @SerialName("allow_edit") val allowEdit: Boolean = false,
    @SerialName("preview_only") val previewOnly: Boolean = false,
    @SerialName("upload_only") val uploadOnly: Boolean = false,
    val note: String = "",
    @SerialName("listed_publicly") val listedPublicly: Boolean = false,
    val slug: String? = null,
)

@Serializable
data class ShareItem(
    val id: String = "",
    val name: String = "",
    @SerialName("remain_downloads") val remainDownloads: Int? = null,
    val visited: Int = 0,
    val downloaded: Int = 0,
    val expires: String? = null,
    val unlocked: Boolean = true,
    @SerialName("password_protected") val passwordProtected: Boolean = false,
    @SerialName("source_type") val sourceType: Int? = null,
    @SerialName("created_at") val createdAt: String = "",
    val expired: Boolean = false,
    val url: String = "",
    val size: Long = 0L,
    @SerialName("is_private") val isPrivate: Boolean = false,
    val password: String = "",
    @SerialName("listed_publicly") val listedPublicly: Boolean = false,
    val slug: String = "",
    @SerialName("share_view") val shareView: Boolean = false,
    @SerialName("allow_upload") val allowUpload: Boolean = false,
    @SerialName("allow_edit") val allowEdit: Boolean = false,
    @SerialName("preview_only") val previewOnly: Boolean = false,
    @SerialName("upload_only") val uploadOnly: Boolean = false,
    val note: String = "",
    @SerialName("show_readme") val showReadme: Boolean = false,
    @SerialName("hide_readme") val hideReadme: Boolean = false,
    @SerialName("source_uri") val sourceUri: String = "",
    @SerialName("file_count") val fileCount: Int = 0,
) {
    val isFolder: Boolean get() = sourceType == 1
    val isEffectivelyExpired: Boolean
        get() = expired || remainDownloads == 0 || (
            !expires.isNullOrBlank() && runCatching {
                java.time.OffsetDateTime.parse(expires).toInstant().toEpochMilli() <= System.currentTimeMillis()
            }.getOrDefault(false)
            )
    val accessModeLabel: String
        get() = when {
            uploadOnly -> "Drop-box"
            allowEdit -> "Edit"
            allowUpload -> "Upload"
            previewOnly -> "Preview only"
            else -> "View & download"
        }
}

@Serializable
data class ListShareResponse(
    val shares: List<ShareItem> = emptyList(),
    val pagination: Pagination = Pagination(),
)

@Serializable
data class BatchDeleteShareRequest(
    val ids: List<String>,
)

@Serializable
data class BasicSiteConfig(
    @SerialName("instance_id") val instanceId: String = "",
    val title: String = "",
)

@Serializable
data class SiteConfig(
    val authn: Boolean = false,
    @SerialName("register_enabled") val registerEnabled: Boolean = false,
    @SerialName("invitation_code") val invitationCode: Boolean = false,
    @SerialName("tos_url") val tosUrl: String = "",
    @SerialName("privacy_policy_url") val privacyPolicyUrl: String = "",
)

@Serializable
data class TaskItem(
    val id: String = "",
    val status: String = "",
    val type: String = "",
    val error: String? = null,
    @SerialName("updated_at") val updatedAt: String = "",
    @SerialName("created_at") val createdAt: String = "",
) {
    val isActive: Boolean get() = status in setOf("queued", "processing", "suspending")
    val isFailed: Boolean get() = status == "error"
    val isTerminal: Boolean get() = status in setOf("completed", "error", "canceled")
    val displayType: String get() = type.substringAfterLast('.').replace('_', ' ').replaceFirstChar { it.uppercase() }
}

@Serializable
data class TaskListResponse(
    val tasks: List<TaskItem> = emptyList(),
    val pagination: Pagination = Pagination(),
)

@Serializable
data class OAuthTokenResponse(
    @SerialName("access_token") val accessToken: String = "",
    @SerialName("refresh_token") val refreshToken: String = "",
    @SerialName("expires_in") val expiresIn: Long = 0,
    @SerialName("token_type") val tokenType: String = "",
)

@Serializable
data class UserInfoResponse(
    val sub: String = "",
    val name: String = "",
    @SerialName("preferred_username") val preferredUsername: String = "",
    val email: String = "",
)
