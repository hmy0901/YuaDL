package com.hmy0901.yuadl.auth

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import com.hmy0901.yuadl.R
import com.hmy0901.yuadl.YuaApplication
import com.hmy0901.yuadl.core.model.Platform
import com.hmy0901.yuadl.ui.theme.YuaDLTheme
import kotlinx.coroutines.launch

/**
 * Dedicated opt-in login helper activity.
 * Opened ONLY when the user explicitly requests to sign in to their own Douyin or Weibo account.
 * Extracted session cookies are encrypted immediately into Android Keystore and never logged.
 */
class PlatformLoginActivity : ComponentActivity() {

    private lateinit var platform: Platform

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val platformName = intent.getStringExtra(EXTRA_PLATFORM) ?: Platform.DOUYIN.name
        platform = runCatching { Platform.valueOf(platformName) }.getOrDefault(Platform.DOUYIN)

        val loginUrl = when (platform) {
            Platform.DOUYIN -> "https://www.douyin.com/"
            Platform.WEIBO -> "https://m.weibo.cn/"
            Platform.UNKNOWN -> "https://www.douyin.com/"
        }

        setContent {
            YuaDLTheme {
                LoginScreen(
                    platform = platform,
                    loginUrl = loginUrl,
                    onBack = { finish() },
                    onSaveSession = { saveCurrentCookies(loginUrl) }
                )
            }
        }
    }

    private fun saveCurrentCookies(targetUrl: String) {
        val cm = CookieManager.getInstance()
        cm.flush()
        val primary = cm.getCookie(targetUrl).orEmpty()
        val secondary = when (platform) {
            Platform.WEIBO -> cm.getCookie("https://weibo.com/").orEmpty()
            Platform.DOUYIN -> cm.getCookie("https://www.iesdouyin.com/").orEmpty()
            else -> ""
        }
        val merged = mergeCookieStrings(primary, secondary)
        if (merged.isBlank()) {
            Toast.makeText(this, getString(R.string.login_no_cookies_found), Toast.LENGTH_SHORT).show()
            return
        }
        val app = application as YuaApplication
        lifecycleScope.launch {
            app.container.secureVault.saveCookieHeader(platform, merged)
            Toast.makeText(this@PlatformLoginActivity, getString(R.string.login_saved_success), Toast.LENGTH_SHORT).show()
            setResult(RESULT_OK)
            finish()
        }
    }

    private fun mergeCookieStrings(a: String, b: String): String {
        val map = linkedMapOf<String, String>()
        listOf(a, b).forEach { raw ->
            raw.split(';').forEach { pair ->
                val trimmed = pair.trim()
                val eq = trimmed.indexOf('=')
                if (eq > 0) {
                    map[trimmed.substring(0, eq)] = trimmed.substring(eq + 1)
                }
            }
        }
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    companion object {
        private const val EXTRA_PLATFORM = "extra_platform"

        fun createIntent(context: Context, platform: Platform): Intent =
            Intent(context, PlatformLoginActivity::class.java).apply {
                putExtra(EXTRA_PLATFORM, platform.name)
            }

        fun clearWebViewCookies() {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LoginScreen(
    platform: Platform,
    loginUrl: String,
    onBack: () -> Unit,
    onSaveSession: () -> Unit
) {
    val platformTitle = when (platform) {
        Platform.DOUYIN -> stringResource(R.string.platform_douyin)
        Platform.WEIBO -> stringResource(R.string.platform_weibo)
        Platform.UNKNOWN -> ""
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.login_screen_title, platformTitle)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                actions = {
                    TextButton(onClick = onSaveSession) {
                        Icon(Icons.Default.Check, contentDescription = null)
                        Text(stringResource(R.string.action_save_login))
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val scheme = request?.url?.scheme?.lowercase()
                                // Stay inside http/https so platform app deep links don't hijack login
                                return scheme != "http" && scheme != "https"
                            }
                        }
                        loadUrl(loginUrl)
                    }
                }
            )
        }
    }
}
