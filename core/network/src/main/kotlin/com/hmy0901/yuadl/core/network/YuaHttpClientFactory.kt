package com.hmy0901.yuadl.core.network

import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

/**
 * Tracks per-host health (recent failures, cooldown windows, EWMA connect+TTFB latency) using a
 * monotonic clock so dead or rate-limited CDN mirrors are deprioritized immediately in favor of
 * healthy equivalent mirrors of the SAME asset—without ever dropping mirrors or mixing assets.
 */
class HostHealthTracker(
    private val clockNanos: () -> Long = { System.nanoTime() }
) {
    private data class HostState(
        val consecutiveFailures: Int = 0,
        val cooldownUntilNanos: Long = 0L,
        val ewmaLatencyMs: Double = 0.0,
        val lastHttpStatus: Int? = null
    )

    private val states = ConcurrentHashMap<String, HostState>()
    private val addressCooldownUntilNanos = ConcurrentHashMap<String, Long>()
    private val lastHealthyIpByHost = ConcurrentHashMap<String, Pair<String, Long>>()

    fun extractHost(url: String): String? = url.toHttpUrlOrNull()?.host?.lowercase()

    /**
     * Records a successful TCP/TLS connection to [ip] for [host], promoting it for fast
     * subsequent lookups within the same session (short 3-minute TTL) while keeping all other
     * OS-resolved IPv6/IPv4 addresses intact as fallbacks.
     */
    fun recordAddressSuccess(host: String, ip: String) {
        val normHost = host.lowercase()
        val key = "$normHost|$ip"
        addressCooldownUntilNanos.remove(key)
        lastHealthyIpByHost[normHost] = ip to (clockNanos() + TimeUnit.MINUTES.toNanos(3))
    }

    /**
     * Deprioritizes a specific IP address that failed TCP/TLS connect for 120 seconds so OkHttp 4
     * does not repeatedly stall on a dead edge IP on subsequent calls, while preserving full
     * dual-stack fallback coverage.
     */
    fun recordAddressFailure(host: String, ip: String) {
        val normHost = host.lowercase()
        val key = "$normHost|$ip"
        addressCooldownUntilNanos[key] = clockNanos() + TimeUnit.SECONDS.toNanos(120)
        val existing = lastHealthyIpByHost[normHost]
        if (existing?.first == ip) {
            lastHealthyIpByHost.remove(normHost, existing)
        }
    }

    /**
     * Orders OS-resolved addresses per RFC 8305 Happy Eyeballs interleaving (v6, v4, v6, v4...)
     * without disabling IPv6 or hardcoding external DNS:
     * 1. Known-healthy session IP first (if still in OS result and TTL valid)
     * 2. Interleaved non-cooled IPv6 & IPv4 addresses (IPv6 first per RFC 8305!)
     * 3. Recently failed/cooled addresses last as fallback (never dropped!)
     */
    fun orderInetAddresses(host: String, addresses: List<InetAddress>): List<InetAddress> {
        if (addresses.size <= 1) return addresses
        val normHost = host.lowercase()
        val now = clockNanos()

        val cooled = mutableListOf<InetAddress>()
        val activeV6 = mutableListOf<InetAddress>()
        val activeV4 = mutableListOf<InetAddress>()
        val preferredIp = lastHealthyIpByHost[normHost]?.takeIf { it.second > now }?.first
        var preferredAddr: InetAddress? = null

        for (addr in addresses) {
            val ip = addr.hostAddress ?: continue
            val cd = addressCooldownUntilNanos["$normHost|$ip"] ?: 0L
            if (cd > now) {
                cooled += addr
                continue
            }
            if (preferredAddr == null && preferredIp != null && ip == preferredIp) {
                preferredAddr = addr
                continue
            }
            when (addr) {
                is Inet6Address -> activeV6 += addr
                is Inet4Address -> activeV4 += addr
                else -> activeV4 += addr
            }
        }

        val result = ArrayList<InetAddress>(addresses.size)
        preferredAddr?.let { result += it }
        var i6 = 0
        var i4 = 0
        while (i6 < activeV6.size || i4 < activeV4.size) {
            if (i6 < activeV6.size) result += activeV6[i6++]
            if (i4 < activeV4.size) result += activeV4[i4++]
        }
        result.addAll(cooled)
        return result
    }

    fun isInCooldown(url: String): Boolean {
        val host = extractHost(url) ?: return false
        val state = states[host] ?: return false
        return state.cooldownUntilNanos > clockNanos()
    }

    /**
     * Reorders equivalent mirror URLs of the SAME asset so healthy mirrors are tried first
     * and recently failed/timed-out mirrors are placed at the end as last-resort fallbacks.
     * Never drops any URL.
     */
    fun orderCandidateUrls(urls: List<String>): List<String> {
        val distinct = urls.filter { it.isNotBlank() }.distinct()
        if (distinct.size <= 1) return distinct
        val now = clockNanos()
        return distinct.withIndex().sortedWith(
            compareBy<IndexedValue<String>> { iv ->
                val host = extractHost(iv.value)
                val st = host?.let { states[it] }
                when {
                    st == null -> 0
                    st.cooldownUntilNanos > now -> 2
                    st.consecutiveFailures > 0 -> 1
                    else -> 0
                }
            }.thenBy { iv ->
                val host = extractHost(iv.value)
                val st = host?.let { states[it] }
                // Keep original priority order among healthy hosts unless one has a known bad latency penalty
                if (st != null && st.consecutiveFailures == 0 && st.ewmaLatencyMs > 1500.0) 1 else 0
            }.thenBy { it.index }
        ).map { it.value }
    }

    fun recordSuccess(url: String, latencyMs: Long = 0L) {
        val host = extractHost(url) ?: return
        states.compute(host) { _, prev ->
            val clamped = latencyMs.coerceAtLeast(0L).toDouble()
            val ewma = if (prev == null || prev.ewmaLatencyMs <= 0.0) {
                clamped
            } else {
                prev.ewmaLatencyMs * 0.7 + clamped * 0.3
            }
            HostState(
                consecutiveFailures = 0,
                cooldownUntilNanos = 0L,
                ewmaLatencyMs = ewma,
                lastHttpStatus = 200
            )
        }
    }

    fun recordFailure(url: String, httpStatus: Int? = null, retryAfterSec: Long? = null) {
        val host = extractHost(url) ?: return
        val now = clockNanos()
        states.compute(host) { _, prev ->
            val fails = (prev?.consecutiveFailures ?: 0) + 1
            val cooldownSec = when {
                retryAfterSec != null && retryAfterSec > 0L -> retryAfterSec.coerceIn(2L, 120L)
                httpStatus == 429 || httpStatus == 503 -> min(120L, 10L * (1L shl min(fails - 1, 3)))
                else -> min(90L, 15L * (1L shl min(fails - 1, 2)))
            }
            HostState(
                consecutiveFailures = fails,
                cooldownUntilNanos = now + TimeUnit.SECONDS.toNanos(cooldownSec),
                ewmaLatencyMs = prev?.ewmaLatencyMs ?: 0.0,
                lastHttpStatus = httpStatus
            )
        }
    }

    fun reset() {
        states.clear()
        addressCooldownUntilNanos.clear()
        lastHealthyIpByHost.clear()
    }
}

/**
 * Wraps Android/JVM [Dns.SYSTEM] with RFC 8305 IPv6/IPv4 address interleaving and short-TTL
 * per-IP reachability memory (never disables IPv6 and never substitutes untrusted DNS servers).
 */
class InterleavedDualStackDns(
    private val delegate: Dns = Dns.SYSTEM,
    private val tracker: HostHealthTracker = YuaHttpClientFactory.defaultHostHealthTracker
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val raw = delegate.lookup(hostname)
        return tracker.orderInetAddresses(hostname, raw)
    }
}

/**
 * Thread-safe monotonic-clock HTTP transfer metrics collector attachable to OkHttp requests
 * via `Request.Builder().tag(TransferMetricsCollector::class.java, collector)`.
 */
class TransferMetricsCollector {
    private val dnsNanos = AtomicLong(0L)
    private val connectNanos = AtomicLong(0L)
    private val tlsNanos = AtomicLong(0L)
    private val ttfbNanos = AtomicLong(0L)
    private val reqCount = AtomicInteger(0)
    private val statuses = ConcurrentHashMap<Int, AtomicInteger>()

    @Volatile
    var lastProtocol: String = ""
        private set

    fun onCallStart() {
        reqCount.incrementAndGet()
    }

    fun addDnsNanos(ns: Long) {
        if (ns > 0L) dnsNanos.addAndGet(ns)
    }

    fun addConnectNanos(ns: Long) {
        if (ns > 0L) connectNanos.addAndGet(ns)
    }

    fun addTlsNanos(ns: Long) {
        if (ns > 0L) tlsNanos.addAndGet(ns)
    }

    fun addTtfbNanos(ns: Long) {
        if (ns > 0L) ttfbNanos.addAndGet(ns)
    }

    fun recordStatus(code: Int) {
        statuses.computeIfAbsent(code) { AtomicInteger(0) }.incrementAndGet()
    }

    fun recordProtocol(protocol: Protocol?) {
        if (protocol != null) lastProtocol = protocol.toString()
    }

    val dnsMs: Long get() = TimeUnit.NANOSECONDS.toMillis(dnsNanos.get())
    val connectMs: Long get() = TimeUnit.NANOSECONDS.toMillis(connectNanos.get())
    val tlsMs: Long get() = TimeUnit.NANOSECONDS.toMillis(tlsNanos.get())
    val ttfbMs: Long get() = TimeUnit.NANOSECONDS.toMillis(ttfbNanos.get())
    val requestCount: Int get() = reqCount.get()
    val statusHistogram: Map<Int, Int> get() = statuses.mapValues { it.value.get() }
}

private class TaggedTransferEventListener(
    private val collector: TransferMetricsCollector?,
    private val hostHealthTracker: HostHealthTracker
) : EventListener() {
    private var dnsStartNs = 0L
    private var connectStartNs = 0L
    private var tlsStartNs = 0L
    private var reqEndNs = 0L
    private var ttfbRecorded = false

    override fun callStart(call: Call) {
        collector?.onCallStart()
    }

    override fun dnsStart(call: Call, domainName: String) {
        dnsStartNs = System.nanoTime()
    }

    override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
        if (dnsStartNs > 0L) {
            collector?.addDnsNanos(System.nanoTime() - dnsStartNs)
            dnsStartNs = 0L
        }
    }

    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
        connectStartNs = System.nanoTime()
    }

    override fun secureConnectStart(call: Call) {
        tlsStartNs = System.nanoTime()
    }

    override fun secureConnectEnd(call: Call, handshake: Handshake?) {
        if (tlsStartNs > 0L) {
            collector?.addTlsNanos(System.nanoTime() - tlsStartNs)
            tlsStartNs = 0L
        }
    }

    override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
        if (connectStartNs > 0L) {
            collector?.addConnectNanos(System.nanoTime() - connectStartNs)
            connectStartNs = 0L
        }
        inetSocketAddress.address?.hostAddress?.let { ip ->
            hostHealthTracker.recordAddressSuccess(call.request().url.host, ip)
        }
        collector?.recordProtocol(protocol)
    }

    override fun connectFailed(
        call: Call,
        inetSocketAddress: InetSocketAddress,
        proxy: Proxy,
        protocol: Protocol?,
        ioe: IOException
    ) {
        if (connectStartNs > 0L) {
            collector?.addConnectNanos(System.nanoTime() - connectStartNs)
            connectStartNs = 0L
        }
        inetSocketAddress.address?.hostAddress?.let { ip ->
            hostHealthTracker.recordAddressFailure(call.request().url.host, ip)
        }
    }

    override fun requestHeadersEnd(call: Call, request: okhttp3.Request) {
        reqEndNs = System.nanoTime()
    }

    override fun requestBodyEnd(call: Call, byteCount: Long) {
        reqEndNs = System.nanoTime()
    }

    override fun responseHeadersStart(call: Call) {
        if (!ttfbRecorded && reqEndNs > 0L) {
            collector?.addTtfbNanos(System.nanoTime() - reqEndNs)
            ttfbRecorded = true
        }
    }

    override fun responseHeadersEnd(call: Call, response: Response) {
        collector?.recordStatus(response.code)
        collector?.recordProtocol(response.protocol)
    }
}

object YuaHttpClientFactory {
    const val DESKTOP_CHROME_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    const val MOBILE_SAFARI_UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1"

    /**
     * Shared process-wide connection pool & dispatcher (HTTP/2 + keep-alive reuse across extraction,
     * probing, batch downloads, and slideshow fetches) + shared host-health mirror tracker.
     */
    val sharedConnectionPool: ConnectionPool by lazy {
        ConnectionPool(16, 5, TimeUnit.MINUTES)
    }

    val sharedDispatcher: Dispatcher by lazy {
        Dispatcher().apply {
            maxRequests = 32
            maxRequestsPerHost = 8
        }
    }

    val defaultHostHealthTracker: HostHealthTracker by lazy { HostHealthTracker() }

    val defaultDns: Dns by lazy { InterleavedDualStackDns(Dns.SYSTEM, defaultHostHealthTracker) }

    private val metricsEventListenerFactory = EventListener.Factory { call ->
        val collector = call.request().tag(TransferMetricsCollector::class.java)
        TaggedTransferEventListener(collector, defaultHostHealthTracker)
    }

    fun createDefaultClient(
        connectTimeoutSec: Long = 10,
        readTimeoutSec: Long = 20,
        writeTimeoutSec: Long = 20,
        followRedirects: Boolean = true
    ): OkHttpClient = OkHttpClient.Builder()
        .connectionPool(sharedConnectionPool)
        .dispatcher(sharedDispatcher)
        .dns(defaultDns)
        .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
        .eventListenerFactory(metricsEventListenerFactory)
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
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .build()
}
