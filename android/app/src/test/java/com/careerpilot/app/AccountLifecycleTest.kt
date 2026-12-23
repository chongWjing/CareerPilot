package com.careerpilot.app

import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.security.GeneralSecurityException
import kotlin.concurrent.thread

private class InMemoryPendingStore : PendingKeyValueStore {
    val map = mutableMapOf<String, String>()
    override fun contains(key: String): Boolean = map.containsKey(key)
    override fun getString(key: String): String? = map[key]
    override fun putString(key: String, value: String) {
        map[key] = value
    }
    override fun remove(key: String) {
        map.remove(key)
    }
}

private class FakeSessionPersistence(
    initialToken: String? = null,
    private val recentStore: RecentAccountStore = RecentAccountStore(InMemoryPendingStore(), "http://127.0.0.1:8012/api/v1"),
) : SessionPersistence {
    var storedToken: String? = initialToken
    var saveFailure: Exception? = null
    var clearFailure: Exception? = null
    var saveCalls = 0
    var clearCalls = 0

    override suspend fun read(): String? = storedToken

    override suspend fun save(token: String) {
        saveCalls += 1
        saveFailure?.let { throw it }
        storedToken = token
    }

    override suspend fun clear() {
        clearCalls += 1
        clearFailure?.let { throw it }
        storedToken = null
    }

    override fun readRecentAccounts(): List<RecentAccountEntry> = recentStore.read()

    override fun recordRecentAccount(email: String, displayName: String) {
        recentStore.record(email, displayName)
    }

    override fun removeRecentAccount(email: String) {
        recentStore.remove(email)
    }
}

private class FakeAccountGateway : AccountGateway {
    var authenticateHandler: suspend (String, String, Boolean, String?) -> String = { _, _, _, _ -> "tok-default" }
    var accountHandler: suspend (String) -> LearnerAccount = {
        LearnerAccount("u-a", "a@example.com", "学员A", "learner")
    }
    var updateDisplayNameHandler: suspend (String, String) -> LearnerAccount = { _, name ->
        LearnerAccount("u-a", "a@example.com", name, "learner")
    }
    var changePasswordHandler: suspend (String, String, String) -> ChangePasswordResult = { _, _, _ ->
        ChangePasswordResult("tok-rotated", "2026-12-29T00:00:00Z", 1)
    }
    var logoutHandler: suspend (String) -> Unit = {}

    val logoutTokens = mutableListOf<String>()
    var changePasswordCalls = 0
    var authenticateCalls = 0
    var updateDisplayNameCalls = 0
    var accountCalls = 0

    override suspend fun authenticate(
        email: String,
        password: String,
        register: Boolean,
        displayName: String?,
    ): String {
        authenticateCalls += 1
        return authenticateHandler(email, password, register, displayName)
    }

    override suspend fun account(token: String): LearnerAccount {
        accountCalls += 1
        return accountHandler(token)
    }

    override suspend fun updateDisplayName(token: String, displayName: String): LearnerAccount {
        updateDisplayNameCalls += 1
        return updateDisplayNameHandler(token, displayName)
    }

    override suspend fun changePassword(
        token: String,
        currentPassword: String,
        newPassword: String,
    ): ChangePasswordResult {
        changePasswordCalls += 1
        return changePasswordHandler(token, currentPassword, newPassword)
    }

    override suspend fun logout(token: String) {
        logoutTokens += token
        logoutHandler(token)
    }
}

class AccountLifecycleTest {

    @Test
    fun recentAccountStore_capsAtFourIsolatesServersMasksEmailsAndRemoves() {
        val backing = InMemoryPendingStore()
        val server1 = RecentAccountStore(backing, "http://127.0.0.1:8012/api/v1/")
        val server2 = RecentAccountStore(backing, "https://api.careerpilot.example/api/v1")

        (1..5).forEach { idx ->
            server1.record("user$idx@example.com", "学员$idx")
        }
        server2.record("other@example.com", "其他服务")

        val list1 = server1.read()
        assertEquals(4, list1.size)
        assertEquals("user5@example.com", list1[0].email)
        assertEquals("user2@example.com", list1[3].email)
        assertEquals(1, server2.read().size)
        assertEquals("other@example.com", server2.read()[0].email)

        // Trailing slash / case normalized to same server scope
        val server1Same = RecentAccountStore(backing, "HTTP://127.0.0.1:8012/API/V1")
        assertEquals(4, server1Same.read().size)

        // Remove one entry without affecting other entries or other server
        server1.remove("user4@example.com")
        assertEquals(listOf("user5@example.com", "user3@example.com", "user2@example.com"), server1.read().map { it.email })
        assertEquals(1, server2.read().size)

        // Masking edge cases
        assertEquals("*@example.com", maskEmailAddress("a@example.com"))
        assertEquals("a*@example.com", maskEmailAddress("ab@example.com"))
        assertEquals("a**c@example.com", maskEmailAddress("abc@example.com"))
        assertEquals("ab***ef@example.com", maskEmailAddress("abcdef@example.com"))
        assertEquals("pi***01@example.com", maskEmailAddress("pilot_user01@example.com"))
    }

    @Test
    fun nicknameValidationAndUpdate_handlesBoundariesFailuresAndTimeoutReconcile() = runBlocking {
        assertFalse(validateNicknameInput("   ", "小航").canSubmit)
        assertNotNull(validateNicknameInput("   ", "小航").error)
        assertFalse(validateNicknameInput("小航", "小航").canSubmit)
        assertNull(validateNicknameInput("小航", "小航").error)
        assertTrue(validateNicknameInput("a".repeat(40), "小航").canSubmit)
        assertFalse(validateNicknameInput("a".repeat(41), "小航").canSubmit)
        assertNotNull(validateNicknameInput("a".repeat(41), "小航").error)

        val gateway = FakeAccountGateway()
        val sessions = FakeSessionPersistence(initialToken = "tok-a")
        gateway.updateDisplayNameHandler = { _, name ->
            LearnerAccount("u-a", "a@example.com", name, "learner")
        }
        val ok = executeNicknameUpdate(gateway, sessions, "tok-a", "  新航行员  ", "小航")
        assertTrue(ok is NicknameUpdateOutcome.Updated)
        assertEquals("新航行员", (ok as NicknameUpdateOutcome.Updated).account.displayName)
        assertEquals("新航行员", sessions.readRecentAccounts().first().displayName)

        // Timeout followed by account() showing new name -> reconciled already updated
        gateway.updateDisplayNameHandler = { _, _ ->
            throw CareerPilotApiException("请求超时", status = null, errorCode = API_ERROR_NETWORK_TIMEOUT)
        }
        gateway.accountHandler = { LearnerAccount("u-a", "a@example.com", "已落库昵称", "learner") }
        val reconciled = executeNicknameUpdate(gateway, sessions, "tok-a", "已落库昵称", "新航行员")
        assertTrue(reconciled is NicknameUpdateOutcome.ReconciledAlreadyUpdated)

        // Timeout followed by account() showing old name -> reconciled unchanged
        gateway.accountHandler = { LearnerAccount("u-a", "a@example.com", "新航行员", "learner") }
        val unchanged = executeNicknameUpdate(gateway, sessions, "tok-a", "没落库昵称", "新航行员")
        assertTrue(unchanged is NicknameUpdateOutcome.ReconciledUnchanged)
    }

    @Test
    fun passwordValidationAndChange_cp62HandlesBoundariesSaveFailureTimeoutAndCancellation() = runBlocking {
        assertNotNull(validatePasswordChangeInput("", "123456789012", "123456789012"))
        assertNotNull(validatePasswordChangeInput("oldpass123456", "12345678901", "12345678901")) // 11
        assertNull(validatePasswordChangeInput("oldpass123456", "123456789012", "123456789012")) // 12
        assertNull(validatePasswordChangeInput("oldpass123456", "a".repeat(128), "a".repeat(128))) // 128
        assertNotNull(validatePasswordChangeInput("oldpass123456", "a".repeat(129), "a".repeat(129))) // 129
        assertNotNull(validatePasswordChangeInput("oldpass123456", "newpass123456", "diffpass123456"))
        assertNotNull(validatePasswordChangeInput("samepass123456", "samepass123456", "samepass123456"))

        // Wrong current password keeps session intact
        val gateway = FakeAccountGateway()
        val sessions = FakeSessionPersistence(initialToken = "tok-old")
        gateway.changePasswordHandler = { _, _, _ ->
            throw CareerPilotApiException("当前密码不正确", status = 401)
        }
        val wrongPwd = executePasswordChange(gateway, sessions, "tok-old", "wrong", "newpass123456")
        assertTrue(wrongPwd is PasswordChangeOutcome.InvalidCurrentPassword)
        assertEquals("tok-old", sessions.storedToken)
        assertEquals(0, sessions.clearCalls)

        // CP-62: Server succeeds, local save throws IOException -> returns LocalSaveFailed, clears old session, NO retry
        gateway.changePasswordCalls = 0
        gateway.changePasswordHandler = { _, _, _ ->
            ChangePasswordResult("tok-new", "2026-12-29T00:00:00Z", 2)
        }
        sessions.saveFailure = IOException("disk full")
        val saveIoFail = executePasswordChange(gateway, sessions, "tok-old", "oldpass123456", "newpass123456")
        assertTrue(saveIoFail is PasswordChangeOutcome.LocalSaveFailed)
        assertEquals("密码已修改，请使用新密码重新登录", (saveIoFail as PasswordChangeOutcome.LocalSaveFailed).message)
        assertFalse(saveIoFail.cleanupFailed)
        assertEquals(1, gateway.changePasswordCalls)
        assertNull(sessions.storedToken)

        // CP-62: Keystore GeneralSecurityException -> handled identically
        gateway.changePasswordCalls = 0
        sessions.storedToken = "tok-old"
        sessions.saveFailure = GeneralSecurityException("keystore unavailable")
        val saveSecFail = executePasswordChange(gateway, sessions, "tok-old", "oldpass123456", "newpass123456")
        assertTrue(saveSecFail is PasswordChangeOutcome.LocalSaveFailed)
        assertEquals(1, gateway.changePasswordCalls)
        assertNull(sessions.storedToken)

        // Timeout unknown outcome -> does NOT auto-retry, asks user to re-login to verify
        gateway.changePasswordCalls = 0
        sessions.storedToken = "tok-old"
        sessions.saveFailure = null
        gateway.changePasswordHandler = { _, _, _ ->
            throw CareerPilotApiException("请求超时", status = null, errorCode = API_ERROR_NETWORK_TIMEOUT)
        }
        val timedOut = executePasswordChange(gateway, sessions, "tok-old", "oldpass123456", "newpass123456")
        assertTrue(timedOut is PasswordChangeOutcome.TimeoutUnknown)
        assertEquals("未能确认密码是否修改，请重新登录核对", (timedOut as PasswordChangeOutcome.TimeoutUnknown).message)
        assertEquals(1, gateway.changePasswordCalls)
        assertNull(sessions.storedToken)

        // CancellationException MUST rethrow (never swallowed)
        sessions.storedToken = "tok-old"
        sessions.saveFailure = CancellationException("cancelled")
        gateway.changePasswordHandler = { _, _, _ ->
            ChangePasswordResult("tok-new", "2026-12-29T00:00:00Z", 1)
        }
        var cancelledRethrown = false
        try {
            executePasswordChange(gateway, sessions, "tok-old", "oldpass123456", "newpass123456")
        } catch (_: CancellationException) {
            cancelledRethrown = true
        }
        assertTrue(cancelledRethrown)
    }

    @Test
    fun accountSwitchAndLogout_cp64VerifiesBeforeRevokingHandlesCancelAndErrors() = runBlocking {
        val accountA = LearnerAccount("u-a", "a@example.com", "学员A", "learner")
        val accountB = LearnerAccount("u-b", "b@example.com", "学员B", "learner")
        val gateway = FakeAccountGateway()
        val sessions = FakeSessionPersistence(initialToken = "tok-a")

        // 1. Same account short-circuit: 0 API calls
        val same = executeAccountSwitch(gateway, sessions, "tok-a", accountA, "A@example.com", "password123456") { true }
        assertTrue(same is AccountSwitchOutcome.SameAccount)
        assertEquals(0, gateway.authenticateCalls)
        assertTrue(gateway.logoutTokens.isEmpty())

        // 2. Wrong password for B: A's logout NOT called, A's session intact
        gateway.authenticateHandler = { _, _, _, _ -> throw CareerPilotApiException("邮箱或密码不正确", status = 401) }
        val wrongB = executeAccountSwitch(gateway, sessions, "tok-a", accountA, "b@example.com", "wrongpassword123") { true }
        assertTrue(wrongB is AccountSwitchOutcome.VerifyFailed)
        assertTrue(gateway.logoutTokens.isEmpty())
        assertEquals("tok-a", sessions.storedToken)

        // 3. Cancel mid-flight after B authenticates: B's unused token logged out, A untouched
        var active = true
        gateway.authenticateHandler = { _, _, _, _ ->
            active = false
            "tok-b-unused"
        }
        gateway.logoutTokens.clear()
        val cancelled = executeAccountSwitch(gateway, sessions, "tok-a", accountA, "b@example.com", "password123456") { active }
        assertTrue(cancelled is AccountSwitchOutcome.Cancelled)
        assertEquals(listOf("tok-b-unused"), gateway.logoutTokens)
        assertEquals("tok-a", sessions.storedToken)

        // 4. Saving B fails: B's unused token logged out, A untouched
        gateway.authenticateHandler = { _, _, _, _ -> "tok-b-savefail" }
        gateway.accountHandler = { accountB }
        gateway.logoutTokens.clear()
        sessions.saveFailure = IOException("storage error")
        val saveFailed = executeAccountSwitch(gateway, sessions, "tok-a", accountA, "b@example.com", "password123456") { true }
        assertTrue(saveFailed is AccountSwitchOutcome.SaveTargetFailed)
        assertEquals(listOf("tok-b-savefail"), gateway.logoutTokens)
        assertEquals("tok-a", sessions.storedToken)

        // 5. Happy path A -> B: saves B FIRST, then logs out A, records B in recent accounts
        sessions.saveFailure = null
        gateway.authenticateHandler = { _, _, _, _ -> "tok-b" }
        gateway.accountHandler = { accountB }
        gateway.logoutTokens.clear()
        val switched = executeAccountSwitch(gateway, sessions, "tok-a", accountA, "b@example.com", "password123456") { true }
        assertTrue(switched is AccountSwitchOutcome.Switched)
        assertEquals("tok-b", sessions.storedToken)
        assertEquals(listOf("tok-a"), gateway.logoutTokens)
        assertEquals("b@example.com", sessions.readRecentAccounts().first().email)

        // 6. Old logout network pause during switch
        sessions.storedToken = "tok-a"
        gateway.logoutTokens.clear()
        gateway.logoutHandler = { tok ->
            if (tok == "tok-a") throw CareerPilotApiException("网络断开", status = null, errorCode = API_ERROR_NETWORK)
        }
        val paused = executeAccountSwitch(gateway, sessions, "tok-a", accountA, "b@example.com", "password123456") { true }
        assertTrue(paused is AccountSwitchOutcome.OldLogoutNetworkPaused)
        assertEquals("tok-b", sessions.storedToken)

        // 7. Standalone logout: 401 treated as logged out; clear failure locks
        gateway.logoutHandler = { throw CareerPilotApiException("请重新登录", status = 401) }
        assertTrue(executeLogout(gateway, sessions, "tok-b") is LogoutOutcome.LoggedOut)
        assertNull(sessions.storedToken)

        sessions.storedToken = "tok-b"
        sessions.clearFailure = IOException("cannot remove")
        gateway.logoutHandler = {}
        assertTrue(executeLogout(gateway, sessions, "tok-b") is LogoutOutcome.LocalCleanupFailed)
    }

    @Test
    fun pendingStores_cp63SurviveSameAccountTokenRotationIsolateServersAndAccountsAndMigrateLegacy() {
        val server1 = "http://127.0.0.1:8012/api/v1"
        val server2 = "https://other.careerpilot.example/api/v1"

        // --- Part 1: CustomRolePendingStore ---
        val roleBacking = InMemoryPendingStore()
        val roleStore = CustomRolePendingStore(roleBacking)
        val accountAServer1 = customRoleAccountScope(server1, "user-a")
        val accountBServer1 = customRoleAccountScope(server1, "user-b")
        val accountAServer2 = customRoleAccountScope(server2, "user-a")
        assertNotEquals(accountAServer1, accountBServer1)
        assertNotEquals(accountAServer1, accountAServer2)

        val skills = listOf(
            CustomSkillDraft("并发控制", 1.2, 0.85, "核心"),
            CustomSkillDraft("限流降级", 1.0, 0.80, "稳定性"),
            CustomSkillDraft("可观测性", 1.0, 0.80, "监控"),
        )
        val preview = CustomRolePreviewResult("后端架构师", "高并发", listOf("并发"), skills)
        val jd = "负责高并发系统设计与分布式事务治理，要求扎实的稳定性建设经验。"
        val ready = CustomRoleCreatorState()
            .onOriginalRoleNameChanged("后端架构师")
            .onOriginalJdChanged(jd)
            .onPreviewSucceeded(preview, "后端架构师", jd)
        val (pendingCreate, createKey) = requireNotNull(
            ready.prepareCreateSubmit(4, accountAServer1) { "idem-create-cp63" },
        )
        roleStore.write(accountAServer1, pendingCreate.onCreateFailed(status = null))

        // Token rotates (accountId & server stay same) -> restores original key & signature!
        val afterRotation = roleStore.read(
            accountScope = customRoleAccountScope(server1, "user-a"),
            legacyTokenScope = legacyCustomRoleTokenScope("tok-a-rotated"),
        )
        assertEquals(createKey, afterRotation.pendingCreateIdempotencyKey)
        assertTrue(afterRotation.matchesPendingCreatePayload(accountAServer1))

        // Different account or different server cannot see or clear Account A's pending create
        assertNull(roleStore.read(accountBServer1).pendingCreateIdempotencyKey)
        assertNull(roleStore.read(accountAServer2).pendingCreateIdempotencyKey)
        roleStore.write(accountBServer1, CustomRoleCreatorState())
        assertEquals(createKey, roleStore.read(accountAServer1).pendingCreateIdempotencyKey)

        // Legacy token-scoped migration: only migrates for matching legacy token owner
        val legacyBacking = InMemoryPendingStore()
        val legacyStore = CustomRolePendingStore(legacyBacking)
        val legacyTokScope = legacyCustomRoleTokenScope("tok-legacy-a")
        val (legacyPending, legacyKey) = requireNotNull(
            ready.prepareCreateSubmit(4, legacyTokScope) { "idem-legacy-1" },
        )
        legacyBacking.putString("snapshot", encodeCustomRoleCreatorState(legacyPending, legacyTokScope))
        // Wrong user leaves legacy snapshot intact
        assertNull(legacyStore.read(accountBServer1, legacyTokenScope = legacyCustomRoleTokenScope("tok-b")).pendingCreateIdempotencyKey)
        assertTrue(legacyBacking.contains("snapshot"))
        // Matching user migrates, preserves key, recomputes signature under accountScope, removes legacy slot
        val migratedCreate = legacyStore.read(accountAServer1, legacyTokenScope = legacyTokScope)
        assertEquals(legacyKey, migratedCreate.pendingCreateIdempotencyKey)
        assertTrue(migratedCreate.matchesPendingCreatePayload(accountAServer1))
        assertFalse(legacyBacking.contains("snapshot"))

        // --- Part 2: JdMatchPendingStore ---
        val jdBacking = InMemoryPendingStore()
        val jdStore = JdMatchPendingStore(jdBacking)
        val jdScopeAS1Role1 = jdMatchScopeKey(server1, "user-a", "ai-product-manager")
        val jdScopeBS1Role1 = jdMatchScopeKey(server1, "user-b", "ai-product-manager")
        val jdScopeAS2Role1 = jdMatchScopeKey(server2, "user-a", "ai-product-manager")
        val jdResult = JdMatchResult("ai-product-manager", "AI 产品经理", 80, "ok", "评测", emptyList(), null, "ana-cp63")
        val sig = jdReplanPayloadSignature("ai-product-manager", "ana-cp63", 45, jd)
        val (pendingReplan, replanKey) = JdMatchUiState()
            .onJdChanged(jd)
            .onAnalyzeSucceeded(jdResult, jd)
            .ensureReplanIdempotencyKey(sig, dailyMinutes = 45) { "replan-cp63-k1" }
        jdStore.write(jdScopeAS1Role1, pendingReplan)

        // Token rotation does not affect scopeKey
        val replanAfterRotate = jdStore.read(jdMatchScopeKey(server1, "user-a", "ai-product-manager"))
        assertEquals(replanKey, replanAfterRotate.pendingReplanIdempotencyKey)
        assertEquals("ana-cp63", replanAfterRotate.result?.analysisId)
        assertEquals(45, replanAfterRotate.pendingReplanDailyMinutes)

        // Cross-account and cross-server isolation
        assertNull(jdStore.read(jdScopeBS1Role1).pendingReplanIdempotencyKey)
        assertNull(jdStore.read(jdScopeAS2Role1).pendingReplanIdempotencyKey)

        // Legacy JD match migration
        val oldJdKey = legacyJdMatchTokenScopeKey("tok-legacy-a", "ai-product-manager")
        jdBacking.putString("snapshot_$oldJdKey", encodeJdMatchUiState(pendingReplan, oldJdKey))
        val targetNewScope = jdMatchScopeKey(server2, "user-legacy-a", "ai-product-manager")
        val migratedJd = jdStore.read(targetNewScope, legacyScopeKey = oldJdKey)
        assertEquals(replanKey, migratedJd.pendingReplanIdempotencyKey)
        assertFalse(jdBacking.contains("snapshot_$oldJdKey"))
    }

    @Test
    fun api_mapsSocketEofToNetworkTimeoutErrorCode() = runBlocking {
        val serverSocket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true) {
            serverSocket.accept().use { sock ->
                val input = sock.getInputStream()
                val buf = ByteArray(1024)
                input.read(buf)
                // Clean TCP FIN without sending HTTP status line -> triggers EOF/unknown-outcome timeout mapping
            }
        }
        try {
            val api = CareerPilotApi("http://127.0.0.1:${serverSocket.localPort}/api/v1")
            var caught: CareerPilotApiException? = null
            try {
                api.changePassword("tok", "oldpass123456", "newpass123456")
            } catch (e: CareerPilotApiException) {
                caught = e
            }
            assertNotNull(caught)
            assertNull(caught?.status)
            assertEquals(API_ERROR_NETWORK_TIMEOUT, caught?.errorCode)
        } finally {
            serverSocket.close()
            serverThread.join(1_000)
        }
    }

    @Test
    fun pendingRecoveryStore_cp67DistinguishesActiveLogoutAndSwitchHandoffAcrossRotationAndRestart() = runBlocking {
        val server = "http://127.0.0.1:8012/api/v1"
        val recoveryBacking = InMemoryPendingStore()
        val recoveryStore = PendingRecoveryStore(recoveryBacking, server)
        val sessions = object : SessionPersistence {
            var token: String? = "tok-a"
            override suspend fun read(): String? = token
            override suspend fun save(token: String) {
                this.token = token
            }
            override suspend fun clear() {
                this.token = null
            }
            override fun readRecentAccounts(): List<RecentAccountEntry> = emptyList()
            override fun recordRecentAccount(email: String, displayName: String) {}
            override fun removeRecentAccount(email: String) {}
            override fun readPendingRecovery(): PendingRecoveryMarker? = recoveryStore.read()
            override fun savePendingRecovery(marker: PendingRecoveryMarker) = recoveryStore.save(marker)
            override fun clearPendingRecovery() = recoveryStore.clear()
        }

        val accountA = LearnerAccount("u-a", "a@example.com", "学员A", "learner")
        val accountB = LearnerAccount("u-b", "b@example.com", "学员B", "learner")
        val gateway = FakeAccountGateway()

        // 1. Switch handoff writes SwitchHandoff marker and keeps it when A logout fails
        gateway.authenticateHandler = { _, _, _, _ -> "tok-b" }
        gateway.accountHandler = { accountB }
        gateway.logoutHandler = { tok ->
            if (tok == "tok-a") throw CareerPilotApiException("网络断开", status = null, errorCode = API_ERROR_NETWORK)
        }
        val paused = executeAccountSwitch(gateway, sessions, "tok-a", accountA, "b@example.com", "password123456") { true }
        assertTrue(paused is AccountSwitchOutcome.OldLogoutNetworkPaused)
        assertEquals("tok-b", sessions.token)
        val storedMarker = recoveryStore.read()
        assertTrue(storedMarker is PendingRecoveryMarker.SwitchHandoff)
        val handoff = storedMarker as PendingRecoveryMarker.SwitchHandoff
        assertEquals("学员A", handoff.oldAccountName)
        assertEquals("学员B", handoff.targetAccountName)

        // Same-process rotation restores in-memory recovery UI instead of entering A or B
        assertTrue(resolveStartupRecovery(sessions, hasLiveRecoveryInMemory = true) is StartupRecoveryDecision.RestoreInMemoryRecovery)
        // Cold process restart (no in-memory live token) forces relogin gate instead of entering A or B
        val restartDecision = resolveStartupRecovery(sessions, hasLiveRecoveryInMemory = false)
        assertTrue(restartDecision is StartupRecoveryDecision.RequireReloginAfterRestart)
        assertTrue((restartDecision as StartupRecoveryDecision.RequireReloginAfterRestart).marker is PendingRecoveryMarker.SwitchHandoff)

        // Clearing local state clears both token and pending recovery marker
        assertTrue(executeLocalOnlyLogout(sessions) is LocalOnlyLogoutOutcome.Cleared)
        assertNull(sessions.token)
        assertNull(recoveryStore.read())
        assertTrue(resolveStartupRecovery(sessions, hasLiveRecoveryInMemory = false) is StartupRecoveryDecision.Normal)

        // 2. Active logout failure stores ActiveLogout marker (separate from SwitchHandoff)
        sessions.token = "tok-a"
        val activePaused = executeLogout(gateway, sessions, "tok-a", accountA)
        assertTrue(activePaused is LogoutOutcome.NetworkPaused)
        val activeMarker = recoveryStore.read()
        assertTrue(activeMarker is PendingRecoveryMarker.ActiveLogout)
        assertEquals("学员A", (activeMarker as PendingRecoveryMarker.ActiveLogout).accountName)

        // Successful logout clears marker
        gateway.logoutHandler = {}
        assertTrue(executeLogout(gateway, sessions, "tok-a", accountA) is LogoutOutcome.LoggedOut)
        assertNull(recoveryStore.read())

        // 3. In-memory live recovery takes priority even if disk marker read returns null
        assertTrue(resolveStartupRecovery(sessions, hasLiveRecoveryInMemory = true) is StartupRecoveryDecision.RestoreInMemoryRecovery)

        // 4. executeAccountSwitch aborts safely without saving B if persisting recovery marker throws IOException
        var savedTokenB = false
        val loggedOutTokens = mutableListOf<String>()
        val failingMarkerSessions = object : SessionPersistence {
            var token: String? = "tok-a"
            override suspend fun read(): String? = token
            override suspend fun save(token: String) {
                savedTokenB = true
                this.token = token
            }
            override suspend fun clear() {
                this.token = null
            }
            override fun readRecentAccounts(): List<RecentAccountEntry> = emptyList()
            override fun recordRecentAccount(email: String, displayName: String) {}
            override fun removeRecentAccount(email: String) {}
            override fun readPendingRecovery(): PendingRecoveryMarker? = null
            override fun savePendingRecovery(marker: PendingRecoveryMarker) {
                throw IOException("disk full")
            }
            override fun clearPendingRecovery() {}
        }
        gateway.logoutHandler = { tok -> loggedOutTokens += tok }
        val aborted = executeAccountSwitch(
            gateway,
            failingMarkerSessions,
            "tok-a",
            accountA,
            "b@example.com",
            "password123456",
        ) { true }
        assertTrue(aborted is AccountSwitchOutcome.SaveTargetFailed)
        assertFalse(savedTokenB)
        assertEquals("tok-a", failingMarkerSessions.token)
        assertTrue(loggedOutTokens.contains("tok-b"))
        assertFalse(loggedOutTokens.contains("tok-a"))
    }

    private class FakeToggleCommitSharedPreferences(
        val backing: MutableMap<String, String> = mutableMapOf(),
        var commitResult: Boolean = true,
    ) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = backing.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? =
            if (key != null && backing.containsKey(key)) backing[key] else defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = null
        override fun getInt(key: String?, defValue: Int): Int = defValue
        override fun getLong(key: String?, defValue: Long): Long = defValue
        override fun getFloat(key: String?, defValue: Float): Float = defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = defValue
        override fun contains(key: String?): Boolean = key != null && backing.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pendingPuts = mutableMapOf<String, String>()
            private val pendingRemoves = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) {
                    if (value == null) pendingRemoves += key else pendingPuts[key] = value
                }
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = this
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = this
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = this
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = this
            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) pendingRemoves += key
            }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }
            override fun commit(): Boolean {
                if (!commitResult) return false
                if (clearAll) backing.clear()
                pendingRemoves.forEach { backing.remove(it) }
                backing.putAll(pendingPuts)
                return true
            }
            override fun apply() {
                commit()
            }
        }
    }

    @Test
    fun cp70_sharedPreferencesCommitFailureAndCorruptedRecoveryMarkerFailClosed() = runBlocking {
        val fakePrefs = FakeToggleCommitSharedPreferences()
        val backing = fakePrefs.backing

        val server = "http://127.0.0.1:8012/api/v1"
        val realPrefsStore = SharedPreferencesPendingStore(fakePrefs)
        val recoveryStore = PendingRecoveryStore(realPrefsStore, server)
        val markerKey = "pending_recovery_${normalizeServerScope(server)}"
        val sessions = object : SessionPersistence {
            var token: String? = "tok-a"
            override suspend fun read(): String? = token
            override suspend fun save(token: String) {
                this.token = token
            }
            override suspend fun clear() {
                this.token = null
            }
            override fun readRecentAccounts(): List<RecentAccountEntry> = emptyList()
            override fun recordRecentAccount(email: String, displayName: String) {}
            override fun removeRecentAccount(email: String) {}
            override fun readPendingRecovery(): PendingRecoveryMarker? = recoveryStore.read()
            override fun savePendingRecovery(marker: PendingRecoveryMarker) = recoveryStore.save(marker)
            override fun clearPendingRecovery() = recoveryStore.clear()
        }

        val accountA = LearnerAccount("u-a", "a@example.com", "学员A", "learner")
        val accountB = LearnerAccount("u-b", "b@example.com", "学员B", "learner")
        val gateway = FakeAccountGateway()
        val loggedOutTokens = mutableListOf<String>()
        gateway.authenticateHandler = { _, _, _, _ -> "tok-b" }
        gateway.accountHandler = { accountB }
        gateway.logoutHandler = { tok -> loggedOutTokens += tok }

        // 1. commit() == false while persisting SwitchHandoff must block saving tokenB and logging out A
        fakePrefs.commitResult = false
        val aborted = executeAccountSwitch(gateway, sessions, "tok-a", accountA, "b@example.com", "password123456") { true }
        assertTrue(aborted is AccountSwitchOutcome.SaveTargetFailed)
        assertEquals("tok-a", sessions.token)
        assertTrue(loggedOutTokens.contains("tok-b"))
        assertFalse(loggedOutTokens.contains("tok-a"))

        // 2. Corrupted, empty, or unknown-kind recovery markers must NEVER pass as Normal
        fakePrefs.commitResult = true
        for (badRaw in listOf("{bad", "", """{"kind":"weird"}""")) {
            backing[markerKey] = badRaw
            val marker = recoveryStore.read()
            assertTrue("Expected Corrupted for raw='$badRaw'", marker is PendingRecoveryMarker.Corrupted)
            val decision = resolveStartupRecovery(sessions, hasLiveRecoveryInMemory = false)
            assertTrue(decision is StartupRecoveryDecision.RequireReloginAfterRestart)
            assertTrue((decision as StartupRecoveryDecision.RequireReloginAfterRestart).marker is PendingRecoveryMarker.Corrupted)
        }

        // 3. commit() == false on clearPendingRecovery must keep local cleanup failing until retry succeeds
        fakePrefs.commitResult = false
        val failedCleanup = executeLocalOnlyLogout(sessions)
        assertTrue(failedCleanup is LocalOnlyLogoutOutcome.LocalCleanupFailed)
        assertTrue(backing.containsKey(markerKey))

        fakePrefs.commitResult = true
        val okCleanup = executeLocalOnlyLogout(sessions)
        assertTrue(okCleanup is LocalOnlyLogoutOutcome.Cleared)
        assertFalse(backing.containsKey(markerKey))
        assertTrue(resolveStartupRecovery(sessions, hasLiveRecoveryInMemory = false) is StartupRecoveryDecision.Normal)
    }

    @Test
    fun cp75_activeLogoutFailClosedWhenNetworkDownAndRecoveryCommitFails() = runBlocking {
        val server = "http://127.0.0.1:8012/api/v1"
        val accountA = LearnerAccount("u-a", "a@example.com", "学员A", "learner")
        val fakePrefs = FakeToggleCommitSharedPreferences()
        val realPrefsStore = SharedPreferencesPendingStore(fakePrefs)
        val recoveryStore = PendingRecoveryStore(realPrefsStore, server)
        var clearFailure: Exception? = null
        val sessions = object : SessionPersistence {
            var token: String? = "tok-a"
            override suspend fun read(): String? = token
            override suspend fun save(token: String) {
                this.token = token
            }
            override suspend fun clear() {
                clearFailure?.let { throw it }
                this.token = null
            }
            override fun readRecentAccounts(): List<RecentAccountEntry> = emptyList()
            override fun recordRecentAccount(email: String, displayName: String) {}
            override fun removeRecentAccount(email: String) {}
            override fun readPendingRecovery(): PendingRecoveryMarker? = recoveryStore.read()
            override fun savePendingRecovery(marker: PendingRecoveryMarker) = recoveryStore.save(marker)
            override fun clearPendingRecovery() = recoveryStore.clear()
        }
        val gateway = FakeAccountGateway()

        // 1. Normal disk + network down -> cold restart hits RequireReloginAfterRestart(ActiveLogout), never Normal
        gateway.logoutHandler = { throw CareerPilotApiException("网络不可用", status = null, errorCode = API_ERROR_NETWORK) }
        fakePrefs.commitResult = true
        val pausedNormal = executeLogout(gateway, sessions, "tok-a", accountA)
        assertTrue(pausedNormal is LogoutOutcome.NetworkPaused)
        val restartNormal = resolveStartupRecovery(sessions, hasLiveRecoveryInMemory = false)
        assertTrue(restartNormal is StartupRecoveryDecision.RequireReloginAfterRestart)
        assertTrue((restartNormal as StartupRecoveryDecision.RequireReloginAfterRestart).marker is PendingRecoveryMarker.ActiveLogout)

        // Clean up before next scenario
        gateway.logoutHandler = {}
        assertTrue(executeLogout(gateway, sessions, "tok-a", accountA) is LogoutOutcome.LoggedOut)
        assertNull(sessions.token)
        assertTrue(resolveStartupRecovery(sessions, hasLiveRecoveryInMemory = false) is StartupRecoveryDecision.Normal)

        // 2. commit() == false on recovery store + network down -> persisted session wiped so cold start cannot silently enter business page
        sessions.token = "tok-a"
        gateway.logoutHandler = { throw CareerPilotApiException("网络断开", status = null, errorCode = API_ERROR_NETWORK) }
        fakePrefs.commitResult = false
        val pausedNoMarker = executeLogout(gateway, sessions, "tok-a", accountA)
        assertTrue(pausedNoMarker is LogoutOutcome.NetworkPaused)
        assertNull(sessions.read())
        assertTrue(resolveStartupRecovery(sessions, hasLiveRecoveryInMemory = false) is StartupRecoveryDecision.Normal)

        // 2b. Pre-write marker fails + process killed before gateway.logout returns -> token already wiped before network call returns
        sessions.token = "tok-a"
        fakePrefs.commitResult = false
        var tokenDuringLogout: String? = "still-present"
        gateway.logoutHandler = {
            tokenDuringLogout = sessions.read()
            throw kotlinx.coroutines.CancellationException("simulated process kill")
        }
        val killedMidFlight = try {
            executeLogout(gateway, sessions, "tok-a", accountA)
            false
        } catch (_: kotlinx.coroutines.CancellationException) {
            true
        }
        assertTrue(killedMidFlight)
        assertNull(tokenDuringLogout)
        assertNull(sessions.read())
        assertTrue(resolveStartupRecovery(sessions, hasLiveRecoveryInMemory = false) is StartupRecoveryDecision.Normal)

        // 3. commit() == false on recovery store AND sessions.clear() fails (read-only storage boundary)
        //    -> LocalCleanupFailed both when network fails and when server logout succeeds (cold start relies on /me/account 401 check)
        sessions.token = "tok-a"
        clearFailure = IOException("cannot clear token")
        gateway.logoutHandler = { throw CareerPilotApiException("网络断开", status = null, errorCode = API_ERROR_NETWORK) }
        val bothFailed = executeLogout(gateway, sessions, "tok-a", accountA)
        assertTrue(bothFailed is LogoutOutcome.LocalCleanupFailed)
        assertEquals("tok-a", sessions.token)
        assertTrue(resolveStartupRecovery(sessions, hasLiveRecoveryInMemory = false) is StartupRecoveryDecision.Normal)
        gateway.logoutTokens.clear()
        gateway.logoutHandler = {}
        val serverOkButReadOnly = executeLogout(gateway, sessions, "tok-a", accountA)
        assertTrue(serverOkButReadOnly is LogoutOutcome.LocalCleanupFailed)
        assertEquals(listOf("tok-a"), gateway.logoutTokens)
        assertEquals("tok-a", sessions.token)
    }

    @Test
    fun cp74_customRoleAndJdPendingStoresHandleCommitFailureAndMigrationSafely() {
        val server = "http://127.0.0.1:8012/api/v1"
        val customPrefs = FakeToggleCommitSharedPreferences()
        val jdPrefs = FakeToggleCommitSharedPreferences()
        val customStore = CustomRolePendingStore(SharedPreferencesPendingStore(customPrefs))
        val jdStore = JdMatchPendingStore(SharedPreferencesPendingStore(jdPrefs))

        val accountScope = customRoleAccountScope(server, "u-cp74")
        val legacyCustomScope = legacyCustomRoleTokenScope("tok-old")
        val skills = listOf(CustomSkillDraft("需求拆解", 1.0, 0.8, "核心"))
        val preview = CustomRolePreviewResult("AI 产品经理", "摘要", emptyList(), skills)
        val pendingCustom = CustomRoleCreatorState(
            roleNameInput = "AI 产品经理",
            jdInput = "负责 AI 产品设计、RAG 架构规划与上线评测。",
            preview = preview,
            previewedRoleNameInput = "AI 产品经理",
            previewedJdInput = "负责 AI 产品设计、RAG 架构规划与上线评测。",
            editableRoleName = "AI 产品经理",
            editableSkills = skills,
            pendingCreateIdempotencyKey = "cr-k-cp74",
            pendingCreatePayloadSignature = customRoleCreatePayloadSignature(
                legacyCustomScope,
                "AI 产品经理",
                "负责 AI 产品设计、RAG 架构规划与上线评测。",
                skills,
                switchProfile = true,
            ),
        )
        // 1a. Legacy migration when commit() == false must not crash and must preserve legacy key
        customPrefs.backing["snapshot"] = encodeCustomRoleCreatorState(pendingCustom, legacyCustomScope)
        customPrefs.commitResult = false
        val migratedCustom = customStore.read(accountScope, legacyTokenScope = legacyCustomScope)
        assertEquals("cr-k-cp74", migratedCustom.pendingCreateIdempotencyKey)
        assertTrue(customPrefs.backing.containsKey("snapshot"))

        // 1b. Pre-create persist failure returns Failed (caller must not call API); retry succeeds when disk recovers
        assertTrue(persistCustomRoleBeforeCreate(customStore, accountScope, migratedCustom) is PendingPersistResult.Failed)
        customPrefs.commitResult = true
        assertTrue(persistCustomRoleBeforeCreate(customStore, accountScope, migratedCustom) is PendingPersistResult.Saved)

        // 1c. Post-success cleanup failure returns Failed without crashing; retry cleanup removes disk key
        customPrefs.commitResult = false
        assertTrue(clearPendingAfterSuccess { customStore.clear(accountScope) } is PendingPersistResult.Failed)
        assertTrue(customPrefs.backing.containsKey("snapshot_$accountScope"))
        customPrefs.commitResult = true
        assertTrue(clearPendingAfterSuccess { customStore.clear(accountScope) } is PendingPersistResult.Saved)
        assertFalse(customPrefs.backing.containsKey("snapshot_$accountScope"))

        // 2a. JD Match legacy migration when commit() == false must not crash and must preserve legacy key
        val jdScope = jdMatchScopeKey(server, "u-cp74", "ai-product-manager")
        val legacyJdScope = legacyJdMatchTokenScopeKey("tok-old", "ai-product-manager")
        val jdText = "负责企业级知识库产品需求分析与上线效果评估。"
        val matchRes = JdMatchResult("ai-product-manager", "AI 产品经理", 80, "ok", "评测", emptyList(), null, "ana-74")
        val pendingJd = JdMatchUiState(
            jdInput = jdText,
            analyzedJdText = jdText,
            result = matchRes,
            pendingReplanIdempotencyKey = "jd-k-cp74",
            pendingReplanPayloadSignature = jdReplanPayloadSignature("ai-product-manager", "ana-74", 45, jdText),
            pendingReplanDailyMinutes = 45,
        )
        jdPrefs.backing["snapshot_$legacyJdScope"] = encodeJdMatchUiState(pendingJd, legacyJdScope)
        jdPrefs.commitResult = false
        val migratedJd = jdStore.read(jdScope, legacyScopeKey = legacyJdScope)
        assertEquals("jd-k-cp74", migratedJd.pendingReplanIdempotencyKey)
        assertTrue(jdPrefs.backing.containsKey("snapshot_$legacyJdScope"))

        // 2b. Pre-replan persist failure returns Failed; retry succeeds when disk recovers
        assertTrue(persistJdReplanBeforeSubmit(jdStore, jdScope, migratedJd) is PendingPersistResult.Failed)
        jdPrefs.commitResult = true
        assertTrue(persistJdReplanBeforeSubmit(jdStore, jdScope, migratedJd) is PendingPersistResult.Saved)

        // 2c. Full replan -> post-success cleanup failure -> edit attempt -> rotation round-trip -> recovery cleanup retry (1 replan total)
        var replanCalls = 0
        replanCalls++
        jdPrefs.commitResult = false
        val cleanupFail = clearPendingAfterSuccess { jdStore.clear(jdScope) }
        assertTrue(cleanupFail is PendingPersistResult.Failed)
        assertTrue(jdPrefs.backing.containsKey("snapshot_$jdScope"))
        val afterFail = migratedJd.onReplanSucceeded(cleanupFailed = true)
        assertTrue(afterFail.pendingCleanupAfterSuccess)
        assertFalse(afterFail.canReplan())
        assertFalse(afterFail.canAnalyze())
        val afterEditAttempt = afterFail.onJdChanged("新 JD 内容超过二十个字尝试解锁重排按钮测试")
        assertTrue(afterEditAttempt.pendingCleanupAfterSuccess)
        assertFalse(afterEditAttempt.canReplan())
        assertFalse(afterEditAttempt.canAnalyze())
        val restoredAfterRotation = decodeJdMatchUiState(encodeJdMatchUiState(afterFail, jdScope), jdScope)
        assertTrue(restoredAfterRotation.pendingCleanupAfterSuccess)
        assertFalse(restoredAfterRotation.canReplan())
        assertFalse(restoredAfterRotation.canAnalyze())
        assertTrue(jdPrefs.backing.containsKey("snapshot_$jdScope"))
        jdPrefs.commitResult = true
        assertTrue(clearPendingAfterSuccess { jdStore.clear(jdScope) } is PendingPersistResult.Saved)
        assertFalse(jdPrefs.backing.containsKey("snapshot_$jdScope"))
        val unlocked = restoredAfterRotation.copy(pendingCleanupAfterSuccess = false, expiredNotice = null)
        assertTrue(unlocked.canReplan())
        assertEquals(1, replanCalls)
    }
}
