package com.hmy0901.yuadl.media

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.view.Surface
import com.hmy0901.yuadl.core.media.DestRect
import com.hmy0901.yuadl.core.media.GlSurfaceLimits
import com.hmy0901.yuadl.core.media.SlideshowPlanCalculator
import com.hmy0901.yuadl.core.media.SourceRect
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Minimal, zero-dependency EGL 1.4 + OpenGL ES 2.0 Surface renderer for MediaCodec video encoders.
 *
 * Beta.7 upgrades:
 * - Directly uploads each photo (automatically partitioned into <= GL_MAX_TEXTURE_SIZE tiles when
 *   photos exceed GPU texture limits) instead of allocating a giant full-canvas software Bitmap.
 * - Uses highp float fragment coordinates, pixel-exact NDC quad mapping, and GL_NEAREST for 1:1
 *   original pixel preservation (zero scaling blur, exact odd-dimension centering, pure black background),
 *   and GL_LINEAR only when explicitly scaling (FIT_CANVAS / FILL_CANVAS_CROP / approved downscale).
 * - Queries and enforces GL_MAX_TEXTURE_SIZE, GL_MAX_VIEWPORT_DIMS, and GL_MAX_RENDERBUFFER_SIZE so
 *   implicit viewport or texture clipping can NEVER silently degrade image quality.
 */
internal class EglSurfaceRenderer(
    private val inputSurface: Surface,
    private val width: Int,
    private val height: Int
) {
    private data class UploadedTile(
        val textureId: Int,
        val vertexBuffer: FloatBuffer
    )

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var programId: Int = 0
    private var posHandle: Int = -1
    private var texHandle: Int = -1
    private var samplerHandle: Int = -1

    private val uploadedTiles = mutableListOf<UploadedTile>()

    var activeGlLimits: GlSurfaceLimits = GlSurfaceLimits()
        private set

    private val texCoordBuffer: FloatBuffer = ByteBuffer.allocateDirect(TEX_COORDS.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply { put(TEX_COORDS); position(0) }

    fun init() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        require(eglDisplay != EGL14.EGL_NO_DISPLAY) { "eglGetDisplay failed" }
        val version = IntArray(2)
        require(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize failed" }

        val eglConfig = chooseWindowConfig(eglDisplay)
        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        require(eglContext != EGL14.EGL_NO_CONTEXT) {
            "eglCreateContext failed (err=0x${Integer.toHexString(EGL14.eglGetError())})"
        }

        val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, inputSurface, surfaceAttribs, 0)
        require(eglSurface != EGL14.EGL_NO_SURFACE) {
            "eglCreateWindowSurface failed (err=0x${Integer.toHexString(EGL14.eglGetError())})"
        }

        require(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            "eglMakeCurrent failed (err=0x${Integer.toHexString(EGL14.eglGetError())})"
        }

        activeGlLimits = queryCurrentContextGlLimits()
        if (width > activeGlLimits.maxViewportWidth || height > activeGlLimits.maxViewportHeight) {
            throw IllegalStateException(
                "Canvas ${width}x${height} exceeds GL_MAX_VIEWPORT_DIMS " +
                    "${activeGlLimits.maxViewportWidth}x${activeGlLimits.maxViewportHeight}"
            )
        }

        val vShader = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fShader = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        programId = GLES20.glCreateProgram()
        GLES20.glAttachShader(programId, vShader)
        GLES20.glAttachShader(programId, fShader)
        GLES20.glLinkProgram(programId)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(programId, GLES20.GL_LINK_STATUS, linkStatus, 0)
        GLES20.glDeleteShader(vShader)
        GLES20.glDeleteShader(fShader)
        require(linkStatus[0] == GLES20.GL_TRUE) {
            "GLES20 program link failed: ${GLES20.glGetProgramInfoLog(programId)}"
        }

        posHandle = GLES20.glGetAttribLocation(programId, "aPosition")
        texHandle = GLES20.glGetAttribLocation(programId, "aTexCoord")
        samplerHandle = GLES20.glGetUniformLocation(programId, "uTexture")

        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisable(GLES20.GL_DITHER)
        GLES20.glViewport(0, 0, width, height)
    }

    /**
     * Uploads [photoBitmap] directly into one or more GL_TEXTURE_2D tiles (each <= maxTextureSize)
     * positioned cleanly onto [destRect] inside the (width x height) canvas.
     *
     * Returns the number of GL tiles created (1 for standard photos <= 4096px; >1 for ultra-large photos).
     */
    fun uploadPhotoForRect(
        photoBitmap: Bitmap,
        srcRect: SourceRect,
        destRect: DestRect,
        isExact1To1: Boolean
    ): Int {
        clearUploadedTiles()

        val clampedSrc = SourceRect(
            left = srcRect.left.coerceIn(0, (photoBitmap.width - 1).coerceAtLeast(0)),
            top = srcRect.top.coerceIn(0, (photoBitmap.height - 1).coerceAtLeast(0)),
            right = srcRect.right.coerceIn(1, photoBitmap.width),
            bottom = srcRect.bottom.coerceIn(1, photoBitmap.height)
        )
        require(clampedSrc.width > 0 && clampedSrc.height > 0) {
            "Empty clamped source rect for bitmap ${photoBitmap.width}x${photoBitmap.height}"
        }

        val maxTileSize = minOf(activeGlLimits.maxTextureSize.coerceAtLeast(256), 4096)
        val tiles = SlideshowPlanCalculator.partitionRenderTiles(
            srcRect = clampedSrc,
            destRect = destRect,
            canvasW = width,
            canvasH = height,
            maxTileSize = maxTileSize
        )

        val filter = if (isExact1To1) GLES20.GL_NEAREST else GLES20.GL_LINEAR
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4)
        // Drain any pre-existing GL error flags before upload
        while (GLES20.glGetError() != GLES20.GL_NO_ERROR) { /* clear */ }

        try {
            for (tile in tiles) {
                val texIds = IntArray(1)
                GLES20.glGenTextures(1, texIds, 0)
                val texId = texIds[0]
                require(texId != 0) { "glGenTextures failed" }

                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, filter)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, filter)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

                val fullBitmapDirect = tile.srcLeft == 0 &&
                    tile.srcTop == 0 &&
                    tile.srcWidth == photoBitmap.width &&
                    tile.srcHeight == photoBitmap.height

                if (fullBitmapDirect) {
                    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, photoBitmap, 0)
                } else {
                    val sub = Bitmap.createBitmap(
                        photoBitmap,
                        tile.srcLeft,
                        tile.srcTop,
                        tile.srcWidth,
                        tile.srcHeight
                    )
                    try {
                        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, sub, 0)
                    } finally {
                        if (sub !== photoBitmap) sub.recycle()
                    }
                }

                val glErr = GLES20.glGetError()
                if (glErr != GLES20.GL_NO_ERROR) {
                    GLES20.glDeleteTextures(1, intArrayOf(texId), 0)
                    throw IllegalStateException(
                        "GL texture upload failed (err=0x${Integer.toHexString(glErr)}) for tile " +
                            "${tile.srcWidth}x${tile.srcHeight} (GL_MAX_TEXTURE_SIZE=${activeGlLimits.maxTextureSize})"
                    )
                }

                val quadVerts = floatArrayOf(
                    tile.ndcLeft, tile.ndcBottom,
                    tile.ndcRight, tile.ndcBottom,
                    tile.ndcLeft, tile.ndcTop,
                    tile.ndcRight, tile.ndcTop
                )
                val vBuf = ByteBuffer.allocateDirect(quadVerts.size * 4)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer()
                    .apply { put(quadVerts); position(0) }

                uploadedTiles += UploadedTile(textureId = texId, vertexBuffer = vBuf)
            }
            return uploadedTiles.size
        } catch (e: Exception) {
            clearUploadedTiles()
            throw e
        }
    }

    fun clearUploadedTiles() {
        if (uploadedTiles.isNotEmpty()) {
            val ids = IntArray(uploadedTiles.size) { uploadedTiles[it].textureId }
            runCatching { GLES20.glDeleteTextures(ids.size, ids, 0) }
            uploadedTiles.clear()
        }
    }

    fun renderFrame(ptsUs: Long) {
        GLES20.glViewport(0, 0, width, height)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        if (uploadedTiles.isNotEmpty()) {
            GLES20.glUseProgram(programId)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glUniform1i(samplerHandle, 0)
            GLES20.glEnableVertexAttribArray(posHandle)
            GLES20.glEnableVertexAttribArray(texHandle)
            GLES20.glVertexAttribPointer(texHandle, 2, GLES20.GL_FLOAT, false, 0, texCoordBuffer)

            for (tile in uploadedTiles) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tile.textureId)
                GLES20.glVertexAttribPointer(posHandle, 2, GLES20.GL_FLOAT, false, 0, tile.vertexBuffer)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            }

            GLES20.glDisableVertexAttribArray(posHandle)
            GLES20.glDisableVertexAttribArray(texHandle)
        }

        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ptsUs * 1000L)
        require(EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
            "eglSwapBuffers failed at ptsUs=$ptsUs (err=0x${Integer.toHexString(EGL14.eglGetError())})"
        }
    }

    fun release() {
        runCatching { clearUploadedTiles() }
        runCatching {
            if (programId != 0) {
                GLES20.glDeleteProgram(programId)
                programId = 0
            }
        }
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            runCatching {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            }
            if (eglSurface != EGL14.EGL_NO_SURFACE) runCatching { EGL14.eglDestroySurface(eglDisplay, eglSurface) }
            if (eglContext != EGL14.EGL_NO_CONTEXT) runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
            runCatching { EGL14.eglTerminate(eglDisplay) }
        }
        eglSurface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        require(compiled[0] == GLES20.GL_TRUE) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            "GLES20 shader compile failed: $log"
        }
        return shader
    }

    companion object {
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        @Volatile
        private var cachedGlLimits: GlSurfaceLimits? = null

        /**
         * Probes device GL_MAX_TEXTURE_SIZE, GL_MAX_VIEWPORT_DIMS, and GL_MAX_RENDERBUFFER_SIZE
         * via a tiny 1x1 offscreen EGL Pbuffer surface (cached once per process).
         */
        fun probeDeviceGlLimits(): GlSurfaceLimits {
            cachedGlLimits?.let { return it }
            val result = runCatching {
                val prevDisplay = EGL14.eglGetCurrentDisplay()
                val prevDraw = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW)
                val prevRead = EGL14.eglGetCurrentSurface(EGL14.EGL_READ)
                val prevCtx = EGL14.eglGetCurrentContext()

                val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
                if (display == EGL14.EGL_NO_DISPLAY) return@runCatching GlSurfaceLimits()
                val ver = IntArray(2)
                if (!EGL14.eglInitialize(display, ver, 0, ver, 1)) return@runCatching GlSurfaceLimits()

                var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
                var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
                try {
                    val attribs = intArrayOf(
                        EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                        EGL14.EGL_RED_SIZE, 8,
                        EGL14.EGL_GREEN_SIZE, 8,
                        EGL14.EGL_BLUE_SIZE, 8,
                        EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                        EGL14.EGL_NONE
                    )
                    val configs = arrayOfNulls<EGLConfig>(1)
                    val num = IntArray(1)
                    if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, num, 0) || num[0] <= 0 || configs[0] == null) {
                        return@runCatching GlSurfaceLimits()
                    }
                    val pbAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
                    pbuffer = EGL14.eglCreatePbufferSurface(display, configs[0]!!, pbAttribs, 0)
                    val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
                    ctx = EGL14.eglCreateContext(display, configs[0]!!, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
                    if (pbuffer == EGL14.EGL_NO_SURFACE || ctx == EGL14.EGL_NO_CONTEXT) {
                        return@runCatching GlSurfaceLimits()
                    }
                    if (!EGL14.eglMakeCurrent(display, pbuffer, pbuffer, ctx)) {
                        return@runCatching GlSurfaceLimits()
                    }
                    queryCurrentContextGlLimits()
                } finally {
                    if (prevDisplay != EGL14.EGL_NO_DISPLAY && prevCtx != EGL14.EGL_NO_CONTEXT) {
                        runCatching { EGL14.eglMakeCurrent(prevDisplay, prevDraw, prevRead, prevCtx) }
                    } else {
                        runCatching {
                            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                        }
                    }
                    if (pbuffer != EGL14.EGL_NO_SURFACE) runCatching { EGL14.eglDestroySurface(display, pbuffer) }
                    if (ctx != EGL14.EGL_NO_CONTEXT) runCatching { EGL14.eglDestroyContext(display, ctx) }
                    if (prevDisplay == EGL14.EGL_NO_DISPLAY) {
                        runCatching { EGL14.eglTerminate(display) }
                    }
                }
            }.getOrDefault(GlSurfaceLimits())

            if (result.probed) {
                cachedGlLimits = result
            }
            return result
        }

        private fun queryCurrentContextGlLimits(): GlSurfaceLimits {
            val maxTex = IntArray(1)
            val maxVp = IntArray(2)
            val maxRb = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTex, 0)
            GLES20.glGetIntegerv(GLES20.GL_MAX_VIEWPORT_DIMS, maxVp, 0)
            GLES20.glGetIntegerv(GLES20.GL_MAX_RENDERBUFFER_SIZE, maxRb, 0)
            val renderer = runCatching { GLES20.glGetString(GLES20.GL_RENDERER) }.getOrNull().orEmpty().ifBlank { "unknown" }
            val version = runCatching { GLES20.glGetString(GLES20.GL_VERSION) }.getOrNull().orEmpty().ifBlank { "unknown" }
            return GlSurfaceLimits(
                maxTextureSize = maxTex[0].takeIf { it > 0 } ?: 4096,
                maxViewportWidth = maxVp[0].takeIf { it > 0 } ?: maxTex[0].takeIf { it > 0 } ?: 4096,
                maxViewportHeight = maxVp[1].takeIf { it > 0 } ?: maxTex[0].takeIf { it > 0 } ?: 4096,
                maxRenderbufferSize = maxRb[0].takeIf { it > 0 } ?: 4096,
                glRenderer = renderer,
                glVersion = version,
                probed = maxTex[0] > 0
            )
        }

        private fun chooseWindowConfig(display: EGLDisplay): EGLConfig {
            val configAttribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0) &&
                numConfigs[0] > 0 && configs[0] != null
            ) {
                return configs[0]!!
            }
            val fallbackAttribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_NONE
            )
            require(
                EGL14.eglChooseConfig(display, fallbackAttribs, 0, configs, 0, 1, numConfigs, 0) &&
                    numConfigs[0] > 0 && configs[0] != null
            ) {
                "eglChooseConfig failed (err=0x${Integer.toHexString(EGL14.eglGetError())})"
            }
            return configs[0]!!
        }

        // Flip Y so Android Bitmap (top-left origin) renders upright in OpenGL ES texture coordinates
        private val TEX_COORDS = floatArrayOf(
            0f, 1f,
            1f, 1f,
            0f, 0f,
            1f, 0f
        )

        private const val VERTEX_SHADER = """
            attribute highp vec4 aPosition;
            attribute highp vec2 aTexCoord;
            varying highp vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = aTexCoord;
            }
        """

        private const val FRAGMENT_SHADER = """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            varying vec2 vTexCoord;
            uniform sampler2D uTexture;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord);
            }
        """
    }
}
