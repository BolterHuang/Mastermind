package com.mastermind.dashboard.ui

import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.StoredCredentials
import kotlinx.coroutines.flow.MutableStateFlow

/** 编辑草稿与授权页之间的进程内交接（同一账号 id 对应同一草稿）。 */
object AuthFlow {
    var draftAccount: QuotaAccount? = null
    var draftCredentials: StoredCredentials = StoredCredentials()
    val lastResult = MutableStateFlow<AuthResult?>(null)

    fun post(result: AuthResult) {
        lastResult.value = result
    }

    fun clearResult() {
        lastResult.value = null
    }
}

data class AuthResult(
    val accountId: String,
    val credentials: StoredCredentials,
    val message: String,
)

/**
 * 编辑页草稿保留：进入 WebView 授权时编辑页会被移出组合，普通 remember 状态会丢失，
 * 因此用进程内草稿保留正在编辑的账号、凭据与 ID（离开编辑页时显式清理）。
 */
object EditDraftStore {
    var workingId: String? = null
    var account: QuotaAccount? = null
    var credentials: StoredCredentials = StoredCredentials()

    fun clear() {
        workingId = null
        account = null
        credentials = StoredCredentials()
    }
}
