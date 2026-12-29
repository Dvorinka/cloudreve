package org.cloudreve.android.api

import kotlinx.serialization.json.JsonElement
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.Field
import retrofit2.http.FormUrlEncoded
import retrofit2.http.GET
import retrofit2.http.HTTP
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Url

interface ApiService {

    @POST("api/v4/session/token")
    suspend fun login(@Body request: PasswordLoginRequest): Response<ApiResponse<JsonElement>>

    @POST("api/v4/session/token/2fa")
    suspend fun verify2FA(@Body request: OtpLoginRequest): Response<ApiResponse<LoginResponse>>

    @FormUrlEncoded
    @POST("api/v4/session/oauth/token")
    suspend fun oauthToken(
        @Field("client_id") clientId: String,
        @Field("grant_type") grantType: String,
        @Field("code") code: String,
        @Field("redirect_uri") redirectUri: String,
        @Field("code_verifier") codeVerifier: String,
    ): Response<OAuthTokenResponse>

    @GET("api/v4/session/oauth/userinfo")
    suspend fun oauthUserInfo(
        @Header("Authorization") bearer: String,
    ): Response<UserInfoResponse>

    @POST("api/v4/session/token/refresh")
    suspend fun refreshToken(@Body request: RefreshTokenRequest): Response<ApiResponse<RefreshTokenResponse>>

    @DELETE("api/v4/session/token")
    suspend fun signOut(@Body request: RefreshTokenRequest): Response<ApiResponse<Unit>>

    @GET("api/v4/user/capacity")
    suspend fun capacity(): Response<ApiResponse<CapacityResponse>>

    @GET("api/v4/site/config/basic")
    suspend fun basicSiteConfig(): Response<ApiResponse<BasicSiteConfig>>

    @GET("api/v4/site/config/explorer")
    suspend fun explorerSiteConfig(): Response<ApiResponse<ExplorerSiteConfig>>

    @GET("api/v4/site/config/login")
    suspend fun siteConfig(): Response<ApiResponse<SiteConfig>>

    @GET("api/v4/file")
    suspend fun listFiles(
        @Query("uri") uri: String,
        @Query("page_size") pageSize: Int = 50,
        @Query("next_page_token") nextPageToken: String? = null,
        @Query("order_by") orderBy: String? = null,
        @Query("order_direction") orderDirection: String? = null,
        @Query("prefer_view") preferView: Boolean? = null,
    ): Response<ApiResponse<ListFileResponse>>

    @PATCH("api/v4/file/view/fields")
    suspend fun patchView(@Body request: PatchViewRequest): Response<ApiResponse<Unit>>

    @GET("api/v4/file/info")
    suspend fun fileInfo(
        @Query("uri") uri: String,
        @Query("extended") extended: Boolean = false,
    ): Response<ApiResponse<FileObject>>

    @GET("api/v4/file/archive")
    suspend fun listArchive(
        @Query("uri") uri: String,
        @Query("entity") entity: String? = null,
        @Query("text_encoding") textEncoding: String? = null,
    ): Response<ApiResponse<ArchiveListResponse>>

    @POST("api/v4/file/url")
    suspend fun fileUrls(@Body request: FileUrlRequest): Response<ApiResponse<FileUrlResponse>>

    @PUT("api/v4/file/content")
    suspend fun putFileContent(
        @Query("uri") uri: String,
        @Query("previous") previous: String? = null,
        @Body body: RequestBody,
    ): Response<ApiResponse<FileObject>>

    @POST("api/v4/file/create")
    suspend fun createFile(@Body request: CreateFileRequest): Response<ApiResponse<FileObject>>

    @PATCH("api/v4/file/metadata")
    suspend fun patchMetadata(@Body request: PatchMetadataRequest): Response<ApiResponse<Unit>>

    @POST("api/v4/file/rename")
    suspend fun renameFile(@Body request: RenameFileRequest): Response<ApiResponse<Unit>>

    @POST("api/v4/file/restore")
    suspend fun restoreFiles(@Body request: RestoreFileRequest): Response<ApiResponse<Unit>>

    @POST("api/v4/file/move")
    suspend fun moveFiles(@Body request: MoveFileRequest): Response<ApiResponse<Unit>>

    @HTTP(method = "DELETE", path = "api/v4/file", hasBody = true)
    suspend fun deleteFiles(@Body request: DeleteFileRequest): Response<ApiResponse<Unit>>

    @DELETE("api/v4/file/trash")
    suspend fun emptyTrash(): Response<ApiResponse<Unit>>

    @POST("api/v4/file/version/current")
    suspend fun setCurrentVersion(@Body request: VersionActionRequest): Response<ApiResponse<Unit>>

    @HTTP(method = "DELETE", path = "api/v4/file/version", hasBody = true)
    suspend fun deleteVersion(@Body request: VersionActionRequest): Response<ApiResponse<Unit>>

    @PUT("api/v4/file/viewerSession")
    suspend fun createViewerSession(@Body request: ViewerSessionRequest): Response<ApiResponse<ViewerSessionResponse>>

    @PUT("api/v4/file/upload")
    suspend fun createUploadSession(@Body request: CreateUploadSessionRequest): Response<ApiResponse<UploadSessionResponse>>

    @POST
    suspend fun uploadChunk(@Url url: String, @Body body: RequestBody): Response<ResponseBody>

    @PUT
    suspend fun uploadChunkPut(@Url url: String, @Body body: RequestBody): Response<ResponseBody>

    @POST
    suspend fun completeUpload(@Url url: String): Response<ResponseBody>

    @GET
    suspend fun download(@Url url: String): Response<ResponseBody>

    @GET("api/v4/file/thumb")
    suspend fun thumb(@Query("uri") uri: String): Response<ApiResponse<ThumbResponse>>

    @GET("api/v4/workflow")
    suspend fun listTasks(
        @Query("page_size") pageSize: Int = 20,
        @Query("category") category: String = "general",
        @Query("next_page_token") nextPageToken: String? = null,
    ): Response<ApiResponse<TaskListResponse>>

    @POST("api/v4/workflow/{id}/retry")
    suspend fun retryTask(@Path("id") id: String): Response<ApiResponse<Unit>>

    @POST("api/v4/workflow/{id}/cancel")
    suspend fun cancelTask(@Path("id") id: String): Response<ApiResponse<Unit>>

    @DELETE("api/v4/workflow/{id}")
    suspend fun deleteTask(@Path("id") id: String): Response<ApiResponse<Unit>>

    @POST("api/v4/workflow/archive")
    suspend fun createArchiveTask(@Body request: ArchiveWorkflowRequest): Response<ApiResponse<TaskItem>>

    @POST("api/v4/workflow/extract")
    suspend fun createExtractTask(@Body request: ArchiveWorkflowRequest): Response<ApiResponse<TaskItem>>

    @POST("api/v4/workflow/download")
    suspend fun createRemoteDownload(@Body request: RemoteDownloadRequest): Response<ApiResponse<TaskItem>>

    @PUT("api/v4/share")
    suspend fun createShare(@Body request: ShareCreateRequest): Response<ApiResponse<String>>

    @POST("api/v4/share/{id}")
    suspend fun editShare(@Path("id") id: String, @Body request: ShareCreateRequest): Response<ApiResponse<String>>

    @GET("api/v4/share")
    suspend fun listShares(
        @Query("page_size") pageSize: Int = 50,
        @Query("order_by") orderBy: String = "created_at",
        @Query("order_direction") orderDirection: String = "desc",
        @Query("next_page_token") nextPageToken: String? = null,
    ): Response<ApiResponse<ListShareResponse>>

    @DELETE("api/v4/share/{id}")
    suspend fun deleteShare(@Path("id") id: String): Response<ApiResponse<Unit>>

    @HTTP(method = "DELETE", path = "api/v4/share", hasBody = true)
    suspend fun batchDeleteShares(@Body request: BatchDeleteShareRequest): Response<ApiResponse<Unit>>

    @PUT("api/v4/user/setting/avatar")
    suspend fun uploadAvatar(@Body body: RequestBody): Response<ApiResponse<Unit>>
}
