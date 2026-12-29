package org.cloudreve.android.api

import org.cloudreve.android.data.AccountStore
import org.cloudreve.android.data.FileRepository
import org.cloudreve.android.network.EndpointRouter
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe pool caching one [ApiClient] and [FileRepository] per connected
 * Cloudreve account so multi-drive browsing, DocumentsProvider roots, and
 * background workers share OkHttp connection pools and token-refresh mutexes.
 */
class AccountClientPool(
    private val accountStore: AccountStore,
    private val router: EndpointRouter,
) {
    private val entries = ConcurrentHashMap<String, Pair<ApiClient, FileRepository>>()

    fun clientFor(accountId: String): ApiClient = getOrCreate(accountId).first

    fun repositoryFor(accountId: String): FileRepository = getOrCreate(accountId).second

    suspend fun activeClient(): ApiClient {
        val id = accountStore.activeAccountIdNow() ?: AccountStore.DEFAULT_ACCOUNT_ID
        return clientFor(id)
    }

    suspend fun activeRepository(): FileRepository {
        val id = accountStore.activeAccountIdNow() ?: AccountStore.DEFAULT_ACCOUNT_ID
        return repositoryFor(id)
    }

    fun evict(accountId: String) {
        entries.remove(accountId)
    }

    private fun getOrCreate(accountId: String): Pair<ApiClient, FileRepository> =
        entries.computeIfAbsent(accountId) {
            val client = ApiClient(accountStore, router, it)
            client to FileRepository(client)
        }
}
