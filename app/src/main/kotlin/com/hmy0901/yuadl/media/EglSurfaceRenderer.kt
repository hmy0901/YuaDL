package com.hmy0901.yuadl.media

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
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
 * Lightweight zero-dependency EGL 1.4 + OpenGL ES 2.0 Surface renderer for MediaCodec video encoders.
 *
 * Beta.8 upgrades:
 * - Preserves Beta.7 direct tiled GL_TEXTURE_2D 1:1 path (`GL_NEAREST`, highp UV, pixel-exact NDC, zero blur).
 * - Adds a high-quality GPU Catmull-Rom 16-tap Bicubic fragment shader (`bicubicProgramId`) when upscaling
 *   smaller photos in Unified Display mode (`PRESERVE_QUALITY_UNIFIED_DISPLAY`), with a 2-pixel source apron
 *   for multi-tile uploads and strict texel-center UV clamping (zero tile seams, zero black-border bleeding).
 * - Adds `GL_TEXTURE_EXTERNAL_OES` (`SurfaceTexture`) video frame rendering (`oesProgramId`) so decoded
 *   Live Photo MP4 clips render directly onto the encoder surface with exact aspect/rect and zero CPU YUV copy.
 */
internal class EglSurfaceRenderer(
    private val inputSurface: Surface,
    private val width: Int,
    private val height: Int
) {
    private data class UploadedTile(
        val textureId: Int,
        val texWidth: Int,
        val texHeight: Int,
        val vertexBuffer: FloatBuffer,
        val texCoordBuffer: FloatBuffer,
        val uvClampMinX: Float,
        val uvClampMinY: Float,
        val uvClampMaxX: Float,
        val uvClampMaxY: Float,
        val useBicubic: Boolean
    )

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    // Standard 2D texture program (1:1 GL_NEAREST or downscale GL_LINEAR)
    private var programId: Int = 0
    private var posHandle: Int = -1
    private var texHandle: Int = -1
    private var samplerHandle: Int = -1

    // High-quality GPU Catmull-Rom Bicubic program (upscaling smaller photos in Unified Display mode)
    private var bicubicProgramId: Int = 0
    private var bicubicPosHandle: Int = -1
    private var bicubicTexHandle: Int = -1
    private var bicubicSamplerHandle: Int = -1
    private var bicubicTexSizeHandle: Int = -1
    private var bicubicUvClampHandle: Int = -1

    // External OES SurfaceTexture program (Live Photo MP4 decoded frames)
    private var oesProgramId: Int = 0
    private var oesPosHandle: Int = -1
    private var oesTexHandle: Int = -1
    private var oesSamplerHandle: Int = -1
    private var oesTexMatrixHandle: Int = -1

    // Optional GPU Catmull-Rom 16-tap Bicubic OES program (upscaling Live Photo MP4 frames cleanly; falls back to oesProgramId if unsupported)
    private var oesBicubicProgramId: Int = 0
    private var oesBicubicPosHandle: Int = -1
    private var oesBicubicTexHandle: Int = -1
    private var oesBicubicSamplerHandle: Int = -1
    private var oesBicubicTexMatrixHandle: Int = -1
    private var oesBicubicSrcSizeHandle: Int = -1
    private var oesBicubicUvClampHandle: Int = -1

    private val uploadedTiles = mutableListOf<UploadedTile>()

    var activeGlLimits: GlSurfaceLimits = GlSurfaceLimits()
        private set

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

        programId = linkProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        posHandle = GLES20.glGetAttribLocation(programId, "aPosition")
        texHandle = GLES20.glGetAttribLocation(programId, "aTexCoord")
        samplerHandle = GLES20.glGetUniformLocation(programId, "uTexture")

        bicubicProgramId = linkProgram(VERTEX_SHADER, BICUBIC_FRAGMENT_SHADER)
        bicubicPosHandle = GLES20.glGetAttribLocation(bicubicProgramId, "aPosition")
        bicubicTexHandle = GLES20.glGetAttribLocation(bicubicProgramId, "aTexCoord")
        bicubicSamplerHandle = GLES20.glGetUniformLocation(bicubicProgramId, "uTexture")
        bicubicTexSizeHandle = GLES20.glGetUniformLocation(bicubicProgramId, "uTexSize")
        bicubicUvClampHandle = GLES20.glGetUniformLocation(bicubicProgramId, "uUvClamp")

        oesProgramId = linkProgram(OES_VERTEX_SHADER, OES_FRAGMENT_SHADER)
        oesPosHandle = GLES20.glGetAttribLocation(oesProgramId, "aPosition")
        oesTexHandle = GLES20.glGetAttribLocation(oesProgramId, "aTexCoord")
        oesSamplerHandle = GLES20.glGetUniformLocation(oesProgramId, "uTexture")
        oesTexMatrixHandle = GLES20.glGetUniformLocation(oesProgramId, "uTexMatrix")

        runCatching {
            val pid = linkProgram(VERTEX_SHADER, OES_BICUBIC_FRAGMENT_SHADER)
            oesBicubicProgramId = pid
            oesBicubicPosHandle = GLES20.glGetAttribLocation(pid, "aPosition")
            oesBicubicTexHandle = GLES20.glGetAttribLocation(pid, "aTexCoord")
            oesBicubicSamplerHandle = GLES20.glGetUniformLocation(pid, "uTexture")
            oesBicubicTexMatrixHandle = GLES20.glGetUniformLocation(pid, "uTexMatrix")
            oesBicubicSrcSizeHandle = GLES20.glGetUniformLocation(pid, "uSrcSize")
            oesBicubicUvClampHandle = GLES20.glGetUniformLocation(pid, "uUvClamp")
        }

        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisable(GLES20.GL_DITHER)
        GLES20.glViewport(0, 0, width, height)
    }

    fun makeCurrent() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY && eglSurface != EGL14.EGL_NO_SURFACE && eglContext != EGL14.EGL_NO_CONTEXT) {
            EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
        }
    }

    /**
     * Uploads [photoBitmap] directly into one or more GL_TEXTURE_2D tiles (each <= maxTextureSize)
     * positioned cleanly onto [destRect] inside the (width x height) canvas.
     *
     * - When [isExact1To1] is true: uses `GL_NEAREST` and standard shader (zero extra resampling!).
     * - When [isScaledUp] is true: uses GPU 16-tap Catmull-Rom bicubic interpolation with 2px source
     *   apron on multi-tile uploads and texel-center UV clamping (zero seams, zero border bleed!).
     */
    fun uploadPhotoForRect(
        photoBitmap: Bitmap,
        srcRect: SourceRect,
        destRect: DestRect,
        isExact1To1: Boolean,
        isScaledUp: Boolean = !isExact1To1 && (destRect.width > srcRect.width || destRect.height > srcRect.height)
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

        val useBicubic = !isExact1To1 && isScaledUp
        val apron = if (useBicubic) 2 else 0
        val maxTileSize = (minOf(activeGlLimits.maxTextureSize.coerceAtLeast(256), 4096) - apron * 2).coerceAtLeast(64)
        val tiles = SlideshowPlanCalculator.partitionRenderTiles(
            srcRect = clampedSrc,
            destRect = destRect,
            canvasW = width,
            canvasH = height,
            maxTileSize = maxTileSize
        )

        val filter = if (isExact1To1 || useBicubic) GLES20.GL_NEAREST else GLES20.GL_LINEAR
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4)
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

                // Expand source sub-bitmap by 2px apron within clampedSrc bounds when bicubic + tiled
                val padLeft = (tile.srcLeft - apron).coerceAtLeast(clampedSrc.left)
                val padTop = (tile.srcTop - apron).coerceAtLeast(clampedSrc.top)
                val padRight = (tile.srcLeft + tile.srcWidth + apron).coerceAtMost(clampedSrc.right)
                val padBottom = (tile.srcTop + tile.srcHeight + apron).coerceAtMost(clampedSrc.bottom)
                val uploadW = padRight - padLeft
                val uploadH = padBottom - padTop

                val fullBitmapDirect = padLeft == 0 &&
                    padTop == 0 &&
                    uploadW == photoBitmap.width &&
                    uploadH == photoBitmap.height

                if (fullBitmapDirect) {
                    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, photoBitmap, 0)
                } else {
                    val sub = Bitmap.createBitmap(photoBitmap, padLeft, padTop, uploadW, uploadH)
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
                            "${uploadW}x${uploadH} (GL_MAX_TEXTURE_SIZE=${activeGlLimits.maxTextureSize})"
                    )
                }

                // UV sub-range inside the uploaded (possibly apron-padded) texture
                val u0 = (tile.srcLeft - padLeft).toFloat() / uploadW.toFloat()
                val u1 = (tile.srcLeft + tile.srcWidth - padLeft).toFloat() / uploadW.toFloat()
                val v0 = (tile.srcTop - padTop).toFloat() / uploadH.toFloat()
                val v1 = (tile.srcTop + tile.srcHeight - padTop).toFloat() / uploadH.toFloat()

                // Flip Y so Android Bitmap (top-left origin) renders upright in OpenGL ES texture coordinates
                val tCoords = floatArrayOf(
                    u0, v1,
                    u1, v1,
                    u0, v0,
                    u1, v0
                )
                val tBuf = ByteBuffer.allocateDirect(tCoords.size * 4)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer()
                    .apply { put(tCoords); position(0) }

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

                // Strict texel-center clamp so bicubic 4x4 taps never sample outside valid image pixels
                val halfTexelX = 0.5f / uploadW.toFloat()
                val halfTexelY = 0.5f / uploadH.toFloat()

                uploadedTiles += UploadedTile(
                    textureId = texId,
                    texWidth = uploadW,
                    texHeight = uploadH,
                    vertexBuffer = vBuf,
                    texCoordBuffer = tBuf,
                    uvClampMinX = halfTexelX,
                    uvClampMinY = halfTexelY,
                    uvClampMaxX = 1f - halfTexelX,
                    uvClampMaxY = 1f - halfTexelY,
                    useBicubic = useBicubic
                )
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
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            for (tile in uploadedTiles) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tile.textureId)
                if (tile.useBicubic) {
                    GLES20.glUseProgram(bicubicProgramId)
                    GLES20.glUniform1i(bicubicSamplerHandle, 0)
                    GLES20.glUniform2f(bicubicTexSizeHandle, tile.texWidth.toFloat(), tile.texHeight.toFloat())
                    GLES20.glUniform4f(
                        bicubicUvClampHandle,
                        tile.uvClampMinX,
                        tile.uvClampMinY,
                        tile.uvClampMaxX,
                        tile.uvClampMaxY
                    )
                    GLES20.glEnableVertexAttribArray(bicubicPosHandle)
                    GLES20.glEnableVertexAttribArray(bicubicTexHandle)
                    GLES20.glVertexAttribPointer(bicubicPosHandle, 2, GLES20.GL_FLOAT, false, 0, tile.vertexBuffer)
                    GLES20.glVertexAttribPointer(bicubicTexHandle, 2, GLES20.GL_FLOAT, false, 0, tile.texCoordBuffer)
                    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                    GLES20.glDisableVertexAttribArray(bicubicPosHandle)
                    GLES20.glDisableVertexAttribArray(bicubicTexHandle)
                } else {
                    GLES20.glUseProgram(programId)
                    GLES20.glUniform1i(samplerHandle, 0)
                    GLES20.glEnableVertexAttribArray(posHandle)
                    GLES20.glEnableVertexAttribArray(texHandle)
                    GLES20.glVertexAttribPointer(posHandle, 2, GLES20.GL_FLOAT, false, 0, tile.vertexBuffer)
                    GLES20.glVertexAttribPointer(texHandle, 2, GLES20.GL_FLOAT, false, 0, tile.texCoordBuffer)
                    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                    GLES20.glDisableVertexAttribArray(posHandle)
                    GLES20.glDisableVertexAttribArray(texHandle)
                }
            }
        }

        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ptsUs * 1000L)
        require(EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
            "eglSwapBuffers failed at ptsUs=$ptsUs (err=0x${Integer.toHexString(EGL14.eglGetError())})"
        }
    }

    /**
     * Creates an external OES texture ID for use with a [android.graphics.SurfaceTexture] backing
     * a MediaCodec Live Photo video decoder.
     */
    fun createExternalOesTexture(): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val texId = ids[0]
        require(texId != 0) { "glGenTextures for OES failed" }
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return texId
    }

    fun deleteTexture(texId: Int) {
        if (texId != 0) runCatching { GLES20.glDeleteTextures(1, intArrayOf(texId), 0) }
    }

    /**
     * Renders a Live Photo hardware-decoded video frame from [oesTextureId] onto [destRect] inside
     * the pure-black (width x height) encoder canvas using the EXACT SAME [SlideshowPlanCalculator.computeUnifiedRenderGeometry]
     * coordinate system as static photos and animated GIFs (zero double-fit, zero aspect drift).
     */
    fun renderExternalOesFrame(
        oesTextureId: Int,
        texMatrix: FloatArray,
        srcWidth: Int,
        srcHeight: Int,
        srcRect: SourceRect,
        destRect: DestRect,
        ptsUs: Long,
        isExact1To1: Boolean = false,
        isScaledUp: Boolean = !isExact1To1 && (destRect.width > srcRect.width || destRect.height > srcRect.height)
    ) {
        GLES20.glViewport(0, 0, width, height)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        val geom = SlideshowPlanCalculator.computeUnifiedRenderGeometry(
            srcWidth = srcWidth,
            srcHeight = srcHeight,
            srcRect = srcRect,
            destRect = destRect,
            canvasW = width,
            canvasH = height
        )

        val quadVerts = floatArrayOf(
            geom.ndcLeft, geom.ndcBottom,
            geom.ndcRight, geom.ndcBottom,
            geom.ndcLeft, geom.ndcTop,
            geom.ndcRight, geom.ndcTop
        )
        val vBuf = ByteBuffer.allocateDirect(quadVerts.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(quadVerts); position(0) }

        val tCoords = floatArrayOf(
            geom.u0, geom.glBottomV,
            geom.u1, geom.glBottomV,
            geom.u0, geom.glTopV,
            geom.u1, geom.glTopV
        )
        val tBuf = ByteBuffer.allocateDirect(tCoords.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(tCoords); position(0) }

        val useOesBicubic = !isExact1To1 && isScaledUp && oesBicubicProgramId != 0
        val filter = if (isExact1To1 || useOesBicubic) GLES20.GL_NEAREST else GLES20.GL_LINEAR

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, filter)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, filter)

        if (useOesBicubic) {
            val sw = srcWidth.coerceAtLeast(1).toFloat()
            val sh = srcHeight.coerceAtLeast(1).toFloat()
            val halfX = 0.5f / sw
            val halfY = 0.5f / sh
            GLES20.glUseProgram(oesBicubicProgramId)
            GLES20.glUniform1i(oesBicubicSamplerHandle, 0)
            GLES20.glUniformMatrix4fv(oesBicubicTexMatrixHandle, 1, false, texMatrix, 0)
            GLES20.glUniform2f(oesBicubicSrcSizeHandle, sw, sh)
            GLES20.glUniform4f(
                oesBicubicUvClampHandle,
                (geom.u0 + halfX).coerceAtMost(geom.u1),
                (geom.glBottomV + halfY).coerceAtMost(geom.glTopV),
                (geom.u1 - halfX).coerceAtLeast(geom.u0),
                (geom.glTopV - halfY).coerceAtLeast(geom.glBottomV)
            )
            GLES20.glEnableVertexAttribArray(oesBicubicPosHandle)
            GLES20.glEnableVertexAttribArray(oesBicubicTexHandle)
            GLES20.glVertexAttribPointer(oesBicubicPosHandle, 2, GLES20.GL_FLOAT, false, 0, vBuf)
            GLES20.glVertexAttribPointer(oesBicubicTexHandle, 2, GLES20.GL_FLOAT, false, 0, tBuf)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(oesBicubicPosHandle)
            GLES20.glDisableVertexAttribArray(oesBicubicTexHandle)
        } else {
            GLES20.glUseProgram(oesProgramId)
            GLES20.glUniform1i(oesSamplerHandle, 0)
            GLES20.glUniformMatrix4fv(oesTexMatrixHandle, 1, false, texMatrix, 0)
            GLES20.glEnableVertexAttribArray(oesPosHandle)
            GLES20.glEnableVertexAttribArray(oesTexHandle)
            GLES20.glVertexAttribPointer(oesPosHandle, 2, GLES20.GL_FLOAT, false, 0, vBuf)
            GLES20.glVertexAttribPointer(oesTexHandle, 2, GLES20.GL_FLOAT, false, 0, tBuf)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(oesPosHandle)
            GLES20.glDisableVertexAttribArray(oesTexHandle)
        }

        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ptsUs * 1000L)
        require(EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
            "eglSwapBuffers (OES) failed at ptsUs=$ptsUs (err=0x${Integer.toHexString(EGL14.eglGetError())})"
        }
    }

    fun release() {
        runCatching { clearUploadedTiles() }
        listOf(programId, bicubicProgramId, oesProgramId, oesBicubicProgramId).forEach { pid ->
            if (pid != 0) runCatching { GLES20.glDeleteProgram(pid) }
        }
        programId = 0
        bicubicProgramId = 0
        oesProgramId = 0
        oesBicubicProgramId = 0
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

    private fun linkProgram(vertSrc: String, fragSrc: String): Int {
        val vShader = compileShader(GLES20.GL_VERTEX_SHADER, vertSrc)
        val fShader = compileShader(GLES20.GL_FRAGMENT_SHADER, fragSrc)
        val pid = GLES20.glCreateProgram()
        GLES20.glAttachShader(pid, vShader)
        GLES20.glAttachShader(pid, fShader)
        GLES20.glLinkProgram(pid)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(pid, GLES20.GL_LINK_STATUS, linkStatus, 0)
        GLES20.glDeleteShader(vShader)
        GLES20.glDeleteShader(fShader)
        require(linkStatus[0] == GLES20.GL_TRUE) {
            "GLES20 program link failed: ${GLES20.glGetProgramInfoLog(pid)}"
        }
        return pid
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

        /**
         * High-quality GPU Catmull-Rom 16-tap Bicubic Fragment Shader with strict texel-center
         * UV clamping (eliminates black-border contamination and multi-tile edge seams).
         */
        private const val BICUBIC_FRAGMENT_SHADER = """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            varying vec2 vTexCoord;
            uniform sampler2D uTexture;
            uniform vec2 uTexSize;
            uniform vec4 uUvClamp;

            vec4 catmullRomWeights(float f) {
                float f2 = f * f;
                float f3 = f2 * f;
                return vec4(
                    -0.5 * f3 + f2 - 0.5 * f,
                     1.5 * f3 - 2.5 * f2 + 1.0,
                    -1.5 * f3 + 2.0 * f2 + 0.5 * f,
                     0.5 * f3 - 0.5 * f2
                );
            }

            void main() {
                vec2 invSize = 1.0 / uTexSize;
                vec2 coord = vTexCoord * uTexSize - 0.5;
                vec2 base = floor(coord);
                vec2 frac = coord - base;
                vec4 wx = catmullRomWeights(frac.x);
                vec4 wy = catmullRomWeights(frac.y);

                vec4 sum = vec4(0.0);
                for (int j = -1; j <= 2; j++) {
                    float wj = (j == -1) ? wy.x : ((j == 0) ? wy.y : ((j == 1) ? wy.z : wy.w));
                    float py = clamp((base.y + float(j) + 0.5) * invSize.y, uUvClamp.y, uUvClamp.w);
                    vec4 row = vec4(0.0);
                    for (int i = -1; i <= 2; i++) {
                        float wi = (i == -1) ? wx.x : ((i == 0) ? wx.y : ((i == 1) ? wx.z : wx.w));
                        float px = clamp((base.x + float(i) + 0.5) * invSize.x, uUvClamp.x, uUvClamp.z);
                        row += texture2D(uTexture, vec2(px, py)) * wi;
                    }
                    sum += row * wj;
                }
                gl_FragColor = vec4(clamp(sum.rgb, 0.0, 1.0), 1.0);
            }
        """

        private const val OES_VERTEX_SHADER = """
            attribute highp vec4 aPosition;
            attribute highp vec2 aTexCoord;
            uniform mat4 uTexMatrix;
            varying highp vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
            }
        """

        private const val OES_FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            varying vec2 vTexCoord;
            uniform samplerExternalOES uTexture;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord);
            }
        """

        /**
         * Catmull-Rom 16-tap Bicubic External OES shader operating in upright display UV space
         * BEFORE applying SurfaceTexture uTexMatrix, preserving exact orientation/crop/aspect
         * across 0/90/180/270-degree rotated Live Photo MP4 streams without border bleed.
         */
        private const val OES_BICUBIC_FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            varying vec2 vTexCoord;
            uniform samplerExternalOES uTexture;
            uniform mat4 uTexMatrix;
            uniform vec2 uSrcSize;
            uniform vec4 uUvClamp;

            vec4 catmullRomWeights(float f) {
                float f2 = f * f;
                float f3 = f2 * f;
                return vec4(
                    -0.5 * f3 + f2 - 0.5 * f,
                     1.5 * f3 - 2.5 * f2 + 1.0,
                    -1.5 * f3 + 2.0 * f2 + 0.5 * f,
                     0.5 * f3 - 0.5 * f2
                );
            }

            void main() {
                vec2 invSize = 1.0 / uSrcSize;
                vec2 coord = vTexCoord * uSrcSize - 0.5;
                vec2 base = floor(coord);
                vec2 frac = coord - base;
                vec4 wx = catmullRomWeights(frac.x);
                vec4 wy = catmullRomWeights(frac.y);

                vec4 sum = vec4(0.0);
                for (int j = -1; j <= 2; j++) {
                    float wj = (j == -1) ? wy.x : ((j == 0) ? wy.y : ((j == 1) ? wy.z : wy.w));
                    float py = clamp((base.y + float(j) + 0.5) * invSize.y, uUvClamp.y, uUvClamp.w);
                    vec4 row = vec4(0.0);
                    for (int i = -1; i <= 2; i++) {
                        float wi = (i == -1) ? wx.x : ((i == 0) ? wx.y : ((i == 1) ? wx.z : wx.w));
                        float px = clamp((base.x + float(i) + 0.5) * invSize.x, uUvClamp.x, uUvClamp.z);
                        vec2 oesUv = (uTexMatrix * vec4(px, py, 0.0, 1.0)).xy;
                        row += texture2D(uTexture, oesUv) * wi;
                    }
                    sum += row * wj;
                }
                gl_FragColor = vec4(clamp(sum.rgb, 0.0, 1.0), 1.0);
            }
        """
    }
}
