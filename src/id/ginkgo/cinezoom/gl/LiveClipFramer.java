package id.ginkgo.cinezoom.gl;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.opengl.Matrix;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import id.ginkgo.cinezoom.model.ClipLayout;

/**
 * Puts the moving picture of a Live Photo into the frame of its still. The frame is the very
 * one of the photo and stands still; only the picture inside it moves. Blocking.
 */
public final class LiveClipFramer {
    private static final long TIMEOUT_US = 10_000L;
    private static final long GIVE_UP_MS = 20_000L;
    private static final int BITRATE = 14_000_000;

    private int copyProgram, overlayProgram, oesTex, overlayTex;
    private final FloatBuffer quad;
    private final float[] st = new float[16];
    private final float[] identity = new float[16];
    private final Object frameLock = new Object();
    private boolean frameReady = false;

    private LiveClipFramer() {
        float[] corners = {-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f};
        quad = ByteBuffer.allocateDirect(corners.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(corners);
        Matrix.setIdentityM(identity, 0);
    }

    /**
     * @param clip    recording of the bare picture; its orientation is honored
     * @param overlay what covers the picture, transparent where it shows through
     * @param hole    where in the overlay the picture belongs
     * @param mirror  flip the picture left to right, like the still of a selfie
     * @param out     receives the new clip, upright and without orientation flag
     */
    public static void process(File clip, Bitmap overlay, Rect hole, boolean mirror, File out) throws Exception {
        new LiveClipFramer().run(clip, overlay, hole, mirror, out);
    }

    private void run(File clip, Bitmap overlay, Rect hole, boolean mirror, File out) throws Exception {
        int width = overlay.getWidth(), height = overlay.getHeight();
        MediaExtractor video = new MediaExtractor();
        MediaExtractor audio = new MediaExtractor();
        MediaCodec decoder = null, encoder = null;
        MediaMuxer muxer = null;
        EglCore egl = null;
        EGLSurface output = null;
        SurfaceTexture texture = null;
        Surface decoderSurface = null, encoderSurface = null;
        HandlerThread callbacks = new HandlerThread("CineZoomLiveFrames");
        try {
            video.setDataSource(clip.getAbsolutePath());
            audio.setDataSource(clip.getAbsolutePath());
            MediaFormat videoFormat = VideoFinisher.select(video, "video/");
            MediaFormat audioFormat = VideoFinisher.select(audio, "audio/");
            if (videoFormat == null) throw new IOException("No video track");
            int rotation = videoFormat.containsKey(MediaFormat.KEY_ROTATION)
                    ? videoFormat.getInteger(MediaFormat.KEY_ROTATION) : 0;

            // Some encoders only take wide pictures: store it sideways then
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            MediaCodecInfo.VideoCapabilities can = encoder.getCodecInfo()
                    .getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).getVideoCapabilities();
            boolean sideways = !can.isSizeSupported(width, height) && can.isSizeSupported(height, width);
            int codedW = sideways ? height : width, codedH = sideways ? width : height;
            MediaFormat target = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, codedW, codedH);
            target.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            target.setInteger(MediaFormat.KEY_BIT_RATE, can.getBitrateRange().clamp(BITRATE));
            target.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
            target.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            encoder.configure(target, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoderSurface = encoder.createInputSurface();
            encoder.start();

            egl = new EglCore();
            output = egl.createWindowSurface(encoderSurface);
            egl.makeCurrent(output);
            createResources(overlay);

            callbacks.start();
            texture = new SurfaceTexture(oesTex);
            texture.setOnFrameAvailableListener(t -> {
                synchronized (frameLock) {
                    frameReady = true;
                    frameLock.notifyAll();
                }
            }, new Handler(callbacks.getLooper()));
            decoderSurface = new Surface(texture);
            videoFormat.setInteger(MediaFormat.KEY_ROTATION, 0); // done below instead
            decoder = MediaCodec.createDecoderByType(videoFormat.getString(MediaFormat.KEY_MIME));
            decoder.configure(videoFormat, decoderSurface, null, 0);
            decoder.start();

            muxer = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            muxer.setOrientationHint(sideways ? 90 : 0);

            // From the finished picture to the stored one: unturn the file, undo the mirror
            float[] picture = new float[16];
            Matrix.setIdentityM(picture, 0);
            Matrix.rotateM(picture, 0, rotation, 0f, 0f, 1f);
            if (mirror) Matrix.scaleM(picture, 0, -1f, 1f, 1f);
            float[] turn = new float[16];
            Matrix.setIdentityM(turn, 0);
            if (sideways) Matrix.rotateM(turn, 0, -90f, 0f, 0f, 1f);
            Matrix.multiplyMM(picture, 0, picture.clone(), 0, turn, 0);
            int[] port = ClipLayout.viewport(hole.left, hole.top, hole.width(), hole.height(), height, sideways);

            VideoFinisher.Tracks tracks = new VideoFinisher.Tracks(muxer, audioFormat);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean fed = false, decoded = false;
            long deadline = System.currentTimeMillis() + GIVE_UP_MS;
            while (!tracks.videoDone) {
                if (System.currentTimeMillis() > deadline) throw new IOException("Framing takes too long");
                if (!fed) fed = VideoFinisher.feed(video, decoder);
                if (!decoded) {
                    int index = decoder.dequeueOutputBuffer(info, TIMEOUT_US);
                    if (index >= 0) {
                        boolean render = info.size > 0;
                        boolean last = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                        long timeUs = info.presentationTimeUs;
                        decoder.releaseOutputBuffer(index, render);
                        if (render) {
                            awaitFrame();
                            texture.updateTexImage();
                            texture.getTransformMatrix(st);
                            GLES20.glViewport(0, 0, codedW, codedH);
                            GLES20.glClearColor(0f, 0f, 0f, 1f);
                            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                            GLES20.glViewport(port[0], port[1], port[2], port[3]);
                            drawPicture(picture);
                            GLES20.glViewport(0, 0, codedW, codedH);
                            drawOverlay(turn);
                            egl.setPresentationTime(output, timeUs * 1000L);
                            egl.swapBuffers(output);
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
        } finally {
            VideoFinisher.closeQuietly(decoder);
            VideoFinisher.closeQuietly(encoder);
            if (muxer != null) {
                try {
                    muxer.release();
                } catch (Exception ignored) {
                }
            }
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

    private void createResources(Bitmap overlay) {
        copyProgram = GlVideoEngine.createProgram(GlVideoEngine.VERTEX_SHADER, GlVideoEngine.FRAGMENT_SHADER_CAPTURE_FBO);
        overlayProgram = GlVideoEngine.createProgram(GlVideoEngine.VERTEX_SHADER, OVERLAY_FRAGMENT);
        int[] ids = new int[2];
        GLES20.glGenTextures(2, ids, 0);
        oesTex = ids[0];
        overlayTex = ids[1];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex);
        VideoFinisher.parameters(GLES11Ext.GL_TEXTURE_EXTERNAL_OES);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTex);
        VideoFinisher.parameters(GLES20.GL_TEXTURE_2D);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, overlay, 0);
    }

    /** Bitmaps start at the top, OpenGL at the bottom. */
    private static final String OVERLAY_FRAGMENT =
            "precision mediump float;\n" +
            "varying vec2 vTexFrozen;\n" +
            "uniform sampler2D uOverlay;\n" +
            "void main() {\n" +
            "  gl_FragColor = texture2D(uOverlay, vec2(vTexFrozen.x, 1.0 - vTexFrozen.y));\n" +
            "}\n";

    private void drawPicture(float[] picture) {
        GLES20.glUseProgram(copyProgram);
        matrix(copyProgram, "uTexMatrix", st);
        matrix(copyProgram, "uLiveMatrix", picture);
        matrix(copyProgram, "uFrozenMatrix", identity);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(copyProgram, "uLiveTex"), 0);
        draw(copyProgram);
    }

    private void drawOverlay(float[] turn) {
        GLES20.glUseProgram(overlayProgram);
        matrix(overlayProgram, "uTexMatrix", identity);
        matrix(overlayProgram, "uLiveMatrix", identity);
        matrix(overlayProgram, "uFrozenMatrix", turn);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTex);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(overlayProgram, "uOverlay"), 0);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA); // bitmaps are premultiplied
        draw(overlayProgram);
        GLES20.glDisable(GLES20.GL_BLEND);
    }

    private static void matrix(int program, String name, float[] value) {
        int location = GLES20.glGetUniformLocation(program, name);
        if (location >= 0) GLES20.glUniformMatrix4fv(location, 1, false, value, 0);
    }

    private void draw(int program) {
        int position = GLES20.glGetAttribLocation(program, "aPos");
        int tex = GLES20.glGetAttribLocation(program, "aTex");
        quad.position(0);
        GLES20.glEnableVertexAttribArray(position);
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 16, quad);
        quad.position(2);
        GLES20.glEnableVertexAttribArray(tex);
        GLES20.glVertexAttribPointer(tex, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }
}
