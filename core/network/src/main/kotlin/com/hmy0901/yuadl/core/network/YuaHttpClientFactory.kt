package com.hmy0901.yuadl.core.network

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object YuaHttpClientFactory {
    const val DESKTOP_CHROME_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    const val MOBILE_SAFARI_UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1"

    fun createDefaultClient(
        connectTimeoutSec: Long = 20,
        readTimeoutSec: Long = 30,
        writeTimeoutSec: Long = 30,
        followRedirects: Boolean = true
    ): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
        .writeTimeout(writeTimeoutSec, TimeUnit.SECONDS)
        .followRedirects(followRedirects)
        .followSslRedirects(followRedirects)
        .retryOnConnectionFailure(true)
        .build()

    fun createNoRedirectClient(base: OkHttpClient = createDefaultClient()): OkHttpClient =
        base.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

    fun createDownloadClient(base: OkHttpClient = createDefaultClient()): OkHttpClient =
        base.newBuilder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
}
