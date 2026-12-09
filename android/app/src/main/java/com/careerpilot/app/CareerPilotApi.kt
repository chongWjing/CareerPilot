package com.careerpilot.app

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal data class RoleSummary(val id: String, val name: String)

internal data class SkillSummary(val name: String, val targetMastery: Double)

internal data class LearningProfile(
    val roleId: String,
    val level: String,
    val goal: String,
    val dailyMinutes: Int,
    val preferences: String,
)

internal class CareerPilotApiException(override val message: String, val status: Int? = null) : Exception(message)

internal class CareerPilotApi(private val baseUrl: String) {
    val isConfigured: Boolean get() = baseUrl.isNotBlank()

    suspend fun roles(): List<RoleSummary> = request("/roles") { body ->
        val array = JSONArray(body)
        List(array.length()) { index ->
            val role = array.getJSONObject(index)
            RoleSummary(role.getString("id"), role.getString("name"))
        }
    }

    suspend fun skills(roleId: String): List<SkillSummary> = request("/roles/${Uri.encode(roleId)}/skills") { body ->
        val array = JSONArray(body)
        List(array.length()) { index ->
            val skill = array.getJSONObject(index)
            SkillSummary(skill.getString("name"), skill.getDouble("target_mastery"))
        }
    }

    suspend fun isLive(): Boolean = request("/health/live") { body ->
        JSONObject(body).getString("status") == "ok"
    }

    suspend fun authenticate(email: String, password: String, register: Boolean): String {
        val path = if (register) "/auth/register" else "/auth/login"
        val payload = JSONObject().put("email", email).put("password", password)
        return request(path, method = "POST", payload = payload) { body ->
            JSONObject(body).getString("access_token").also { token ->
                if (token.isBlank()) throw JSONException("Missing session token")
            }
        }
    }

    suspend fun logout(token: String) = request("/auth/logout", method = "POST", token = token) { Unit }

    suspend fun profile(token: String): LearningProfile? = request("/me/profile", token = token, decode = ::decodeProfile)

    suspend fun saveProfile(token: String, profile: LearningProfile): LearningProfile {
        val payload = JSONObject()
            .put("role_id", profile.roleId)
            .put("level", profile.level)
            .put("goal", profile.goal)
            .put("daily_minutes", profile.dailyMinutes)
            .put("preferences", profile.preferences)
        return request("/me/profile", method = "PUT", token = token, payload = payload) { body ->
            decodeProfile(body) ?: throw JSONException("Missing saved profile")
        }
    }

    suspend fun currentPlan(token: String): TrainingPlan? = request("/plans/current", token = token) { body ->
        JSONObject(body).optJSONObject("plan")?.let(::decodeTrainingPlan)
    }

    suspend fun startDiagnosis(token: String, key: String): DiagnosticAttempt = request(
        "/attempts", method = "POST", token = token, idempotencyKey = key,
        payload = JSONObject().put("kind", "diagnostic"), decode = ::decodeDiagnosticAttempt,
    )

    suspend fun diagnosis(token: String, attemptId: String): DiagnosticAttempt =
        request("/attempts/${Uri.encode(attemptId)}", token = token, decode = ::decodeDiagnosticAttempt)

    suspend fun submitDiagnosis(
        token: String, attemptId: String, key: String, answers: Map<String, String>,
    ): DiagnosticAttempt = request(
        "/attempts/${Uri.encode(attemptId)}/submit", method = "POST", token = token, idempotencyKey = key,
        payload = JSONObject().put("answers", JSONObject(answers)), decode = ::decodeDiagnosticAttempt,
    )

    private fun decodeProfile(body: String): LearningProfile? {
        val response = JSONObject(body)
        if (response.has("profile") && response.isNull("profile")) return null
        val profile = response.getJSONObject("profile")
        return LearningProfile(
            roleId = profile.getString("role_id"),
            level = profile.getString("level"),
            goal = profile.getString("goal"),
            dailyMinutes = profile.getInt("daily_minutes"),
            preferences = profile.optString("preferences"),
        )
    }

    private suspend fun <T> request(
        path: String,
        method: String = "GET",
        token: String? = null,
        payload: JSONObject? = null,
        idempotencyKey: String? = null,
        decode: (String) -> T,
    ): T = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            val request = URL(baseUrl + path).openConnection() as HttpURLConnection
            connection = request
            request.requestMethod = method
            request.instanceFollowRedirects = false
            request.connectTimeout = 4_000
            request.readTimeout = 8_000
            request.setRequestProperty("Accept", "application/json")
            if (token != null) request.setRequestProperty("Authorization", "Bearer $token")
            if (idempotencyKey != null) request.setRequestProperty("Idempotency-Key", idempotencyKey)
            if (payload != null) {
                val bytes = payload.toString().toByteArray(Charsets.UTF_8)
                request.doOutput = true
                request.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                request.setFixedLengthStreamingMode(bytes.size)
                request.outputStream.use { it.write(bytes) }
            }
            val code = request.responseCode
            if (code !in 200..299) {
                val message = when (code) {
                    401 -> if (token == null) "邮箱或密码不正确" else "登录已失效，请重新登录"
                    404 -> "没有找到所请求的数据"
                    409 -> if (path == "/auth/register") "该邮箱已注册，可直接登录" else "操作发生冲突，请稍后重试"
                    422 -> "请检查填写的内容"
                    429 -> "操作过于频繁，请稍后重试"
                    else -> "服务暂不可用（HTTP $code）"
                }
                throw CareerPilotApiException(message, code)
            }
            val body = if (code == HttpURLConnection.HTTP_NO_CONTENT) "" else {
                request.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
            decode(body)
        } catch (_: IOException) {
            throw CareerPilotApiException("无法连接服务，请检查网络和 API 地址")
        } catch (_: JSONException) {
            throw CareerPilotApiException("服务返回了无法读取的数据")
        } finally {
            connection?.disconnect()
        }
    }
}
