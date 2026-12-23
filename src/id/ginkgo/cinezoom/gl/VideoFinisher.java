package id.ginkgo.cinezoom.gl;

import android.content.Context;
import android.graphics.Bitmap;
import android.opengl.GLUtils;
import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.net.Uri;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.Matrix;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import id.ginkgo.cinezoom.media.MediaStoreHelper;
import id.ginkgo.cinezoom.media.watermark.VideoOverlay;
import id.ginkgo.cinezoom.media.watermark.WatermarkInfo;
import id.ginkgo.cinezoom.media.watermark.WatermarkRenderer;
import id.ginkgo.cinezoom.model.CoordinateMapper;
import id.ginkgo.cinezoom.model.TapTrack;
import id.ginkgo.cinezoom.segmentation.SceneSegmenter;
import id.ginkgo.cinezoom.segmentation.Segmenters;

/**
 * Redoes the bokeh of a finished recording: every frame is decoded, segmented, blurred and
 * encoded again, without the time pressure of the live preview. Audio is copied unchanged.
 * Blocking; run it on a background thread.
 */
public final class VideoFinisher {
    private static final long TIMEOUT_US = 10_000L;
    private static final int ANALYSIS_WIDTH = 540;

    public static final class Job {
        public final Uri source;
        public final TapTrack taps;
        /** Width / height of the viewfinder the taps were made on. */
        public final float viewAspect;
        /** The preview was mirrored but the recording is not. */
        public final boolean mirrored;
        public final float fStop;
        /** Video watermark to add, or null. */
        public final WatermarkRenderer stamp;
        public final WatermarkInfo caption;

        public Job(Uri source, TapTrack taps, float viewAspect, boolean mirrored, float fStop,
                   WatermarkRenderer stamp, WatermarkInfo caption) {
            this.stamp = stamp;
            this.caption = caption;
            this.source = source;
            this.taps = taps;
            this.viewAspect = viewAspect;
            this.mirrored = mirrored;
            this.fStop = fStop;
        }
    }

    public interface Progress {
        void onProgress(int percent);
    }

    private static final String BLEND_VERTEX =
            "attribute vec4 aPos;\n" +
            "attribute vec2 aTex;\n" +
            "uniform mat4 uTexMatrix;\n" +
            "uniform mat4 uUpright;\n" +
            "varying vec2 vTexOes;\n" +
            "varying vec2 vUpright;\n" +
            "void main() {\n" +
            "  gl_Position = aPos;\n" +
            "  vTexOes = (uTexMatrix * vec4(aTex, 0.0, 1.0)).xy;\n" +
            "  vUpright = (uUpright * vec4(aTex - 0.5, 0.0, 1.0)).xy + 0.5;\n" +
            "}\n";

    private static final String BLEND_FRAGMENT =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "uniform samplerExternalOES uFrame;\n" +
            "uniform sampler2D uBlur;\n" +
            "uniform sampler2D uMask;\n" +
            "uniform float uStrength;\n" +
            "varying vec2 vTexOes;\n" +
            "varying vec2 vUpright;\n" +
            "void main() {\n" +
            "  vec4 sharp = texture2D(uFrame, vTexOes);\n" +
            "  float m = clamp(texture2D(uMask, vUpright).r * uStrength, 0.0, 1.0);\n" +
            "  gl_FragColor = mix(sharp, texture2D(uBlur, vUpright), m);\n" +
            "}\n";

    private final Context context;
    private volatile boolean cancelled = false;

    private int program, blurProgram, copyProgram, stampProgram, stampTex;
    private int oesTex, maskTex, analysisTex, analysisFbo, sharpTex, sharpFbo, blurATex, blurAFbo, blurBTex, blurBFbo;
    private final FloatBuffer quad;
    private final float[] stMatrix = new float[16];
    private final float[] identity = new float[16];
    private final float[] toCoded = new float[16];
    private final float[] toUpright = new float[16];
    private final Object frameLock = new Object();
    private boolean frameReady = false;

    public VideoFinisher(Context context) {
        this.context = context.getApplicationContext();
        float[] corners = {-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f};
        quad = ByteBuffer.allocateDirect(corners.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(corners);
    }

    public void cancel() {
        cancelled = true;
    }

    /** @return the new video, or null when cancelled. */
    public Uri process(Job job, Progress progress) throws Exception {
        int rotation = 0;
        long durationUs = 0;
        int bitrate = 0;
        MediaMetadataRetriever info = new MediaMetadataRetriever();
        try {
            info.setDataSource(context, job.source);
            rotation = number(info, MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION, 0);
            durationUs = 1000L * number(info, MediaMetadataRetriever.METADATA_KEY_DURATION, 0);
            bitrate = number(info, MediaMetadataRetriever.METADATA_KEY_BITRATE, 0);
        } finally {
            info.release();
        }

        MediaExtractor video = new MediaExtractor();
        MediaExtractor audio = new MediaExtractor();
        MediaCodec decoder = null;
        MediaCodec encoder = null;
        MediaMuxer muxer = null;
        EglCore egl = null;
        EGLSurface output = null;
        SurfaceTexture texture = null;
        Surface decoderSurface = null;
        Surface encoderSurface = null;
        HandlerThread callbacks = new HandlerThread("CineZoomFinishFrames");
        MediaStoreHelper.PendingFile file = null;
        boolean success = false;
        try (ParcelFileDescriptor in = context.getContentResolver().openFileDescriptor(job.source, "r")) {
            video.setDataSource(in.getFileDescriptor());
            audio.setDataSource(in.getFileDescriptor());
            MediaFormat videoFormat = select(video, "video/");
            MediaFormat audioFormat = select(audio, "audio/");
            if (videoFormat == null) throw new IOException("No video track");
            int width = videoFormat.getInteger(MediaFormat.KEY_WIDTH);
            int height = videoFormat.getInteger(MediaFormat.KEY_HEIGHT);
            String mime = videoFormat.getString(MediaFormat.KEY_MIME);
            int fps = videoFormat.containsKey(MediaFormat.KEY_FRAME_RATE)
                    ? videoFormat.getInteger(MediaFormat.KEY_FRAME_RATE) : 30;

            MediaFormat target = MediaFormat.createVideoFormat(mime, width, height);
            target.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            target.setInteger(MediaFormat.KEY_BIT_RATE, bitrate > 0 ? bitrate : width * height * 8);
            target.setInteger(MediaFormat.KEY_FRAME_RATE, Math.max(24, fps));
            target.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            encoder = MediaCodec.createEncoderByType(mime);
            encoder.configure(target, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoderSurface = encoder.createInputSurface();
            encoder.start();

            egl = new EglCore();
            output = egl.createWindowSurface(encoderSurface);
            egl.makeCurrent(output);
            boolean sideways = rotation == 90 || rotation == 270;
            int uprightW = sideways ? height : width;
            int uprightH = sideways ? width : height;
            int analysisW = Math.min(ANALYSIS_WIDTH, uprightW) & ~1;
            int analysisH = Math.round(analysisW * uprightH / (float) uprightW) & ~1;
            createResources(analysisW, analysisH);
            if (job.stamp != null) {
                uploadStamp(VideoOverlay.create(job.stamp, job.caption, uprightW, uprightH)
                        .counterRotated(rotation).bitmap);
            }
            Matrix.setIdentityM(identity, 0);
            Matrix.setIdentityM(toCoded, 0);
            Matrix.rotateM(toCoded, 0, rotation, 0f, 0f, 1f);
            Matrix.setIdentityM(toUpright, 0);
            Matrix.rotateM(toUpright, 0, -rotation, 0f, 0f, 1f);

            callbacks.start();
            texture = new SurfaceTexture(oesTex);
            texture.setDefaultBufferSize(width, height);
            texture.setOnFrameAvailableListener(t -> {
                synchronized (frameLock) {
                    frameReady = true;
                    frameLock.notifyAll();
                }
            }, new Handler(callbacks.getLooper()));
            decoderSurface = new Surface(texture);
            // Keep the stored orientation; rotation is applied here and again by the player
            videoFormat.setInteger(MediaFormat.KEY_ROTATION, 0);
            decoder = MediaCodec.createDecoderByType(mime);
            decoder.configure(videoFormat, decoderSurface, null, 0);
            decoder.start();

            file = MediaStoreHelper.createPendingVideo(context, MediaStoreHelper.timestampName("CINE_AI", "mp4"));
            muxer = new MediaMuxer(file.pfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            muxer.setOrientationHint(rotation);

            SceneSegmenter segmenter = Segmenters.create(context, false);
            ByteBuffer pixels = ByteBuffer.allocateDirect(analysisW * analysisH * 4).order(ByteOrder.nativeOrder());
            Tracks tracks = new Tracks(muxer, audioFormat);
            MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean decoded = false;
            int lastPercent = -1;
            float fade = -1f; // the finished clip starts with its blur already in place
            int untilNextAnalysis = 0;
            boolean found = false;
            float camera = uprightW / (float) uprightH;

            while (!tracks.videoDone) {
                if (cancelled) return null;
                if (!inputDone) inputDone = feed(video, decoder);

                if (!decoded) {
                    int index = decoder.dequeueOutputBuffer(bufferInfo, TIMEOUT_US);
                    if (index >= 0) {
                        boolean render = bufferInfo.size > 0;
                        boolean last = (bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                        long timeUs = bufferInfo.presentationTimeUs;
                        decoder.releaseOutputBuffer(index, render);
                        if (render) {
                            awaitFrame();
                            texture.updateTexImage();
                            texture.getTransformMatrix(stMatrix);

                            // 1. upright copy for the segmenter. The matte is reused for a
                            // frame or two, which keeps long clips from taking forever.
                            if (untilNextAnalysis-- <= 0) {
                                drawCapture(analysisFbo, analysisW, analysisH, toCoded);
                                int[] argb = read(analysisFbo, analysisW, analysisH, pixels);
                                int maskW = analysisW / 2;
                                int maskH = analysisH / 2;
                                float[] mask = new float[maskW * maskH];
                                SceneSegmenter.Result result = segmenter.segment(argb, analysisW, analysisH,
                                        subjectAt(job, timeUs, camera), maskW, maskH, mask);
                                found = result.found;
                                if (found) uploadMask(mask, maskW, maskH);
                                untilNextAnalysis = result.usedObjectModel ? 2 : 1;
                            }
                            float aim = found ? 1f : 0f;
                            fade = fade < 0f ? aim : fade + (aim - fade) * 0.25f;

                            // 2. background-only blur, then 3. the composite into the encoder
                            blur(analysisW, analysisH, job.fStop);
                            egl.makeCurrent(output);
                            composite(width, height, strength(job.fStop) * fade);
                            if (job.stamp != null) drawStamp();
                            egl.setPresentationTime(output, timeUs * 1000L);
                            egl.swapBuffers(output);

                            int percent = durationUs > 0 ? (int) Math.min(99, timeUs * 100 / durationUs) : 0;
                            if (percent != lastPercent) {
                                lastPercent = percent;
                                progress.onProgress(percent);
                            }
                        }
                        if (last) {
                            decoded = true;
                            encoder.signalEndOfInputStream();
                        }
                    }
                }
                tracks.drain(encoder, decoded);
            }
            tracks.copyAudio(audio);
            muxer.stop();
            success = true;
            progress.onProgress(100);
            return file.uri;
        } finally {
            closeQuietly(decoder);
            closeQuietly(encoder);
            if (muxer != null) {
                try {
                    muxer.release();
                } catch (Exception ignored) {
                }
            }
            if (file != null) MediaStoreHelper.finalizePendingVideo(context, file, success);
            if (decoderSurface != null) decoderSurface.release();
            if (texture != null) texture.release();
            if (egl != null) {
                if (output != null) egl.destroySurface(output);
                egl.release();
            }
            if (encoderSurface != null) encoderSurface.release();
            callbacks.quitSafely();
            video.release();
            audio.release();
        }
    }

    private static int number(MediaMetadataRetriever info, int key, int fallback) {
        try {
            return Integer.parseInt(info.extractMetadata(key));
        } catch (Exception e) {
            return fallback;
        }
    }

    private static MediaFormat select(MediaExtractor extractor, String prefix) {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            MediaFormat format = extractor.getTrackFormat(i);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(prefix)) {
                extractor.selectTrack(i);
                return format;
            }
        }
        return null;
    }

    private static boolean feed(MediaExtractor video, MediaCodec decoder) {
        int index = decoder.dequeueInputBuffer(TIMEOUT_US);
        if (index < 0) return false;
        ByteBuffer buffer = decoder.getInputBuffer(index);
        int size = video.readSampleData(buffer, 0);
        if (size < 0) {
            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            return true;
        }
        decoder.queueInputBuffer(index, 0, size, video.getSampleTime(), 0);
        video.advance();
        return false;
    }

    private void awaitFrame() throws Exception {
        synchronized (frameLock) {
            long deadline = System.currentTimeMillis() + 2500L;
            while (!frameReady) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) throw new IOException("Decoder produced no frame");
                frameLock.wait(left);
            }
            frameReady = false;
        }
    }

    /** The tap in force at this moment, moved from viewfinder to video coordinates. */
    private static SceneSegmenter.Target subjectAt(Job job, long timeUs, float videoAspect) {
        TapTrack.Point p = job.taps.at(timeUs);
        if (p == null || !p.tapped) return SceneSegmenter.Target.none();
        // Both the viewfinder and the video are center crops of the same camera picture
        float[] full = CoordinateMapper.cropToFull(p.x, p.y, job.viewAspect, 9f / 16f);
        float[] video = CoordinateMapper.fullToCrop(full[0], full[1], videoAspect, 9f / 16f);
        float x = job.mirrored ? 1f - video[0] : video[0];
        return SceneSegmenter.Target.tapAt(Math.max(0.02f, Math.min(0.98f, x)),
                Math.max(0.02f, Math.min(0.98f, video[1])));
    }

    private static float strength(float fStop) {
        return Math.max(0.32f, Math.min(1.0f, (8.8f - fStop) / 7.4f));
    }

    // ==================== GL ====================

    private void createResources(int w, int h) {
        program = GlVideoEngine.createProgram(BLEND_VERTEX, BLEND_FRAGMENT);
        blurProgram = GlVideoEngine.createProgram(GlVideoEngine.VERTEX_SHADER, GlVideoEngine.FRAGMENT_SHADER_SEPARABLE_BLUR);
        copyProgram = GlVideoEngine.createProgram(GlVideoEngine.VERTEX_SHADER, GlVideoEngine.FRAGMENT_SHADER_CAPTURE_FBO);
        int[] textures = new int[6];
        GLES20.glGenTextures(6, textures, 0);
        oesTex = textures[0];
        maskTex = textures[1];
        analysisTex = textures[2];
        sharpTex = textures[3];
        blurATex = textures[4];
        blurBTex = textures[5];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex);
        parameters(GLES11Ext.GL_TEXTURE_EXTERNAL_OES);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTex);
        parameters(GLES20.GL_TEXTURE_2D);

        int[] fbos = new int[4];
        GLES20.glGenFramebuffers(4, fbos, 0);
        analysisFbo = fbos[0];
        sharpFbo = fbos[1];
        blurAFbo = fbos[2];
        blurBFbo = fbos[3];
        target(analysisFbo, analysisTex, w, h);
        target(sharpFbo, sharpTex, w, h);
        target(blurAFbo, blurATex, w, h);
        target(blurBFbo, blurBTex, w, h);
    }

    private static void parameters(int kind) {
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
    }

    private static void target(int fbo, int texture, int w, int h) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        parameters(GLES20.GL_TEXTURE_2D);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, texture, 0);
    }

    private void draw(int prog) {
        int position = GLES20.glGetAttribLocation(prog, "aPos");
        int tex = GLES20.glGetAttribLocation(prog, "aTex");
        quad.position(0);
        GLES20.glEnableVertexAttribArray(position);
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 16, quad);
        quad.position(2);
        GLES20.glEnableVertexAttribArray(tex);
        GLES20.glVertexAttribPointer(tex, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    private void matrix(int prog, String name, float[] value) {
        int location = GLES20.glGetUniformLocation(prog, name);
        if (location >= 0) GLES20.glUniformMatrix4fv(location, 1, false, value, 0);
    }

    private void bind(int prog, String name, int unit, int kind, int texture) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit);
        GLES20.glBindTexture(kind, texture);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, name), unit);
    }

    /** Draws the decoded frame upright into a framebuffer. */
    private void drawCapture(int fbo, int w, int h, float[] rotate) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
        GLES20.glViewport(0, 0, w, h);
        GLES20.glUseProgram(copyProgram);
        matrix(copyProgram, "uTexMatrix", stMatrix);
        matrix(copyProgram, "uLiveMatrix", rotate);
        matrix(copyProgram, "uFrozenMatrix", identity);
        bind(copyProgram, "uLiveTex", 0, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex);
        draw(copyProgram);
    }

    /** @return the framebuffer as top-down ARGB. */
    private static int[] read(int fbo, int w, int h, ByteBuffer pixels) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
        pixels.position(0);
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels);
        int[] argb = new int[w * h];
        for (int y = 0; y < h; y++) {
            int src = (h - 1 - y) * w * 4;
            for (int x = 0; x < w; x++, src += 4) {
                argb[y * w + x] = 0xFF000000 | ((pixels.get(src) & 0xFF) << 16)
                        | ((pixels.get(src + 1) & 0xFF) << 8) | (pixels.get(src + 2) & 0xFF);
            }
        }
        return argb;
    }

    private void uploadMask(float[] mask, int w, int h) {
        ByteBuffer data = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder());
        for (int y = h - 1; y >= 0; y--) {
            for (int x = 0; x < w; x++) {
                byte v = (byte) Math.round(mask[y * w + x] * 255f);
                data.put(v).put(v).put(v).put((byte) 255);
            }
        }
        data.position(0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTex);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, data);
    }

    private void blur(int w, int h, float fStop) {
        drawCapture(sharpFbo, w, h, toCoded);
        float amount = Math.max(0.25f, Math.min(1.0f, (8.5f - fStop) / 7.1f));
        // Steps are relative to the 360 px wide buffer the live preview blurs
        float step = (1.15f + amount * 2.15f) / 360f;
        float aspect = w / (float) h;
        pass(sharpTex, blurAFbo, w, h, step * 0.8f, 0f);
        pass(blurATex, blurBFbo, w, h, 0f, step * 0.8f * aspect);
        pass(blurBTex, blurAFbo, w, h, step * 0.45f, 0f);
        pass(blurATex, blurBFbo, w, h, 0f, step * 0.45f * aspect);
    }

    private void pass(int source, int fbo, int w, int h, float stepX, float stepY) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
        GLES20.glViewport(0, 0, w, h);
        GLES20.glUseProgram(blurProgram);
        matrix(blurProgram, "uTexMatrix", identity);
        matrix(blurProgram, "uLiveMatrix", identity);
        matrix(blurProgram, "uFrozenMatrix", identity);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(blurProgram, "uStep"), stepX, stepY);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(blurProgram, "uHighlightBoost"), 0.45f);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(blurProgram, "uMaskWeight"), 1f);
        bind(blurProgram, "uSrcTex", 0, GLES20.GL_TEXTURE_2D, source);
        bind(blurProgram, "uMaskTex", 1, GLES20.GL_TEXTURE_2D, maskTex);
        draw(blurProgram);
    }

    private void composite(int w, int h, float strength) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glViewport(0, 0, w, h);
        GLES20.glUseProgram(program);
        matrix(program, "uTexMatrix", stMatrix);
        matrix(program, "uUpright", toUpright);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uStrength"), strength);
        bind(program, "uFrame", 0, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex);
        bind(program, "uBlur", 1, GLES20.GL_TEXTURE_2D, blurBTex);
        bind(program, "uMask", 2, GLES20.GL_TEXTURE_2D, maskTex);
        draw(program);
    }

    private void uploadStamp(Bitmap bitmap) {
        stampProgram = GlVideoEngine.createProgram(GlVideoEngine.VERTEX_SHADER, GlVideoEngine.FRAGMENT_SHADER_OVERLAY);
        int[] ids = new int[1];
        GLES20.glGenTextures(1, ids, 0);
        stampTex = ids[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, stampTex);
        parameters(GLES20.GL_TEXTURE_2D);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0);
    }

    private void drawStamp() {
        GLES20.glUseProgram(stampProgram);
        matrix(stampProgram, "uTexMatrix", identity);
        matrix(stampProgram, "uLiveMatrix", identity);
        matrix(stampProgram, "uFrozenMatrix", identity);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(stampProgram, "uRotated"), 0f);
        bind(stampProgram, "uOverlay", 0, GLES20.GL_TEXTURE_2D, stampTex);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        draw(stampProgram);
        GLES20.glDisable(GLES20.GL_BLEND);
    }

    private static void closeQuietly(MediaCodec codec) {
        if (codec == null) return;
        try {
            codec.stop();
        } catch (Exception ignored) {
        }
        try {
            codec.release();
        } catch (Exception ignored) {
        }
    }

    /** Writes the encoded video and then the untouched audio into the muxer. */
    private static final class Tracks {
        private final MediaMuxer muxer;
        private final MediaFormat audioFormat;
        private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        private int videoTrack = -1;
        private int audioTrack = -1;
        boolean videoDone = false;

        Tracks(MediaMuxer muxer, MediaFormat audioFormat) {
            this.muxer = muxer;
            this.audioFormat = audioFormat;
        }

        void drain(MediaCodec encoder, boolean inputEnded) {
            while (true) {
                int index = encoder.dequeueOutputBuffer(info, inputEnded ? TIMEOUT_US : 0);
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    videoTrack = muxer.addTrack(encoder.getOutputFormat());
                    if (audioFormat != null) audioTrack = muxer.addTrack(audioFormat);
                    muxer.start();
                } else if (index >= 0) {
                    ByteBuffer data = encoder.getOutputBuffer(index);
                    boolean config = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                    if (!config && info.size > 0 && videoTrack >= 0) {
                        data.position(info.offset);
                        data.limit(info.offset + info.size);
                        muxer.writeSampleData(videoTrack, data, info);
                    }
                    boolean last = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    encoder.releaseOutputBuffer(index, false);
                    if (last) {
                        videoDone = true;
                        return;
                    }
                } else {
                    return;
                }
            }
        }

        void copyAudio(MediaExtractor audio) {
            if (audioTrack < 0) return;
            ByteBuffer buffer = ByteBuffer.allocate(256 * 1024);
            MediaCodec.BufferInfo sample = new MediaCodec.BufferInfo();
            for (int size = audio.readSampleData(buffer, 0); size >= 0; size = audio.readSampleData(buffer, 0)) {
                sample.set(0, size, audio.getSampleTime(), MediaCodec.BUFFER_FLAG_KEY_FRAME);
                muxer.writeSampleData(audioTrack, buffer, sample);
                audio.advance();
            }
        }
    }
}
