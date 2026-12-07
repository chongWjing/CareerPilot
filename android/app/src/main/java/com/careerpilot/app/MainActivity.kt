package com.careerpilot.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val scope = rememberCoroutineScope()
                    val configured = BuildConfig.API_BASE_URL.isNotBlank()
                    var status by remember {
                        mutableStateOf(if (configured) "等待检查" else "尚未配置服务地址")
                    }
                    var checking by remember { mutableStateOf(false) }

                    Column(
                        modifier = Modifier
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                            .padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text("CareerPilot", style = MaterialTheme.typography.headlineMedium)
                        Text(status, style = MaterialTheme.typography.bodyLarge)
                        Button(
                            enabled = configured && !checking,
                            onClick = {
                                checking = true
                                status = "正在检查服务…"
                                scope.launch {
                                    status = probeHealth()
                                    checking = false
                                }
                            },
                        ) {
                            Text("检查服务连接")
                        }
                    }
                }
            }
        }
    }
}

private suspend fun probeHealth(): String = withContext(Dispatchers.IO) {
    val url = URL(BuildConfig.API_BASE_URL + "/health/live")
    val connection = url.openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 4_000
        connection.readTimeout = 4_000
        val code = connection.responseCode
        if (code != HttpURLConnection.HTTP_OK) {
            return@withContext "服务暂不可用（HTTP $code）"
        }

        val body = connection.inputStream.bufferedReader().use { it.readText() }
        if (JSONObject(body).optString("status") == "ok") "已连接服务" else "服务返回异常"
    } catch (_: IOException) {
        "无法连接服务，请检查网络和 API 地址"
    } catch (_: JSONException) {
        "服务返回异常"
    } finally {
        connection.disconnect()
    }
}
