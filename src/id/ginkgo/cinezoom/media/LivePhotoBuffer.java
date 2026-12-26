package id.ginkgo.cinezoom.media;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaRecorder;
import android.net.Uri;
import android.util.Log;
import android.view.Surface;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import id.ginkgo.cinezoom.model.AppSettings;

/**
 * Rolling Ring-Buffer Live Photo / Android Motion Photo Engine:
 * - Continuously encodes lightweight aspect-matched 30fps H.264 (+ optional AAC audio) into an in-memory
 *   ~2.6s ring buffer while LIVE mode is enabled in Photo/Portrait/Macro modes (zero disk I/O until shutter!).
 * - Records the bare picture in the selected aspect ratio: 4:3 (1080x1440), 16:9 (1080x1920), or 1:1.
 *   The frame of a watermark is added afterwards by LiveClipFramer, taken from the finished still.
 * - When shutter fires, waits ~1.1s post-capture, muxes ~1.3s pre-shutter + ~1.1s post-shutter (~2.4s clip)
 *   without re-encoding in <15ms, and embeds it into the final JPEG with standards-compliant
 *   Google Motion Photo v1 + MicroVideo v1 XMP metadata so it plays in Google Photos AND CineZoom Gallery!
 */
public class LivePhotoBuffer {
    private static final String TAG = "CineZoom.LivePhoto";

    private static final int TARGET_4_3_W = 1080;
    private static final int TARGET_4_3_H = 1440;
    private static final int TARGET_16_9_W = 1080;
    private static final int TARGET_16_9_H = 1920;
    private static final int TARGET_1_1_SIZE = 1080;
    private static final int TARGET_FPS = 30;
    private static final int TARGET_BITRATE = 16_000_000;
    private static final long MAX_BUFFER_SPAN_US = 3_000_000L;
    private static final long PRE_SHUTTER_TARGET_US = 1_300_000L;
    public static final long POST_SHUTTER_MS = 1100L;

    private static final Pattern PAT_MICRO_OFFSET = Pattern.compile("MicroVideoOffset=\"(\\d+)\"");
    private static final Pattern PAT_ITEM_LENGTH = Pattern.compile("video/mp4\"[^>]*?Length=\"(\\d+)\"");

    private static class EncodedSample {
        final byte[] data;
        final long ptsUs;
        final int flags;

        EncodedSample(byte[] data, long ptsUs, int flags) {
            this.data = data;
            this.ptsUs = ptsUs;
            this.flags = flags;
        }
    }

    public static class CaptureResultData {
        public final byte[] mp4Bytes;
        public final long presentationTimestampUs;
        public final long durationUs;

        public CaptureResultData(byte[] mp4Bytes, long presentationTimestampUs, long durationUs) {
            this.durationUs = durationUs;
            this.mp4Bytes = mp4Bytes;
            this.presentationTimestampUs = presentationTimestampUs;
        }
    }

    public static class CaptureTicket {
        private final CountDownLatch latch = new CountDownLatch(1);
        private volatile CaptureResultData result = null;
        private final long recordingStartNs;
        private final long delayNs;
        volatile long clipStartUs = 0L;

        /** @param delayNs time a frame usually takes from the sensor to the recording */
        CaptureTicket(long recordingStartNs, long delayNs) {
            this.recordingStartNs = recordingStartNs;
            this.delayNs = delayNs;
        }

        /** Where in the clip a picture was taken, given its time on System.nanoTime's clock. */
        long momentOf(long takenNs) {
            return (takenNs + delayNs - recordingStartNs) / 1000L - clipStartUs;
        }

        void complete(CaptureResultData data) {
            this.result = data;
            latch.countDown();
        }

        public CaptureResultData await(long timeoutMs) {
            try {
                latch.await(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ignored) {
            }
            return result;
        }
    }

    private final Context context;
    private final Object bufLock = new Object();
    private final ArrayDeque<EncodedSample> videoRing = new ArrayDeque<>();
    private final ArrayDeque<EncodedSample> audioRing = new ArrayDeque<>();

    private MediaCodec videoCodec;
    private Surface inputSurface;
    private MediaFormat videoOutputFormat;
    private final MediaCodec.BufferInfo vInfo = new MediaCodec.BufferInfo();

    private MediaCodec audioCodec;
    private AudioRecord audioRecord;
    private MediaFormat audioOutputFormat;
    private Thread audioThread;

    private volatile boolean running = false;
    private int activeAspectRatio = AppSettings.ASPECT_4_3;
    private int actualWidth = TARGET_4_3_W;
    private int actualHeight = TARGET_4_3_H;
    private boolean landscapeRotated = false;
    private long startEpochNs = 0L;

    public LivePhotoBuffer(Context context) {
        this.context = context.getApplicationContext();
    }

    /** The camera picture size for a photo aspect ratio, as {width, height} in portrait. */
    public static int[] sizeFor(int photoAspectRatio) {
        if (photoAspectRatio == AppSettings.ASPECT_16_9) return new int[]{TARGET_16_9_W, TARGET_16_9_H};
        if (photoAspectRatio == AppSettings.ASPECT_1_1) return new int[]{TARGET_1_1_SIZE, TARGET_1_1_SIZE};
        return new int[]{TARGET_4_3_W, TARGET_4_3_H};
    }

    /** @param wantW and wantH frame size, larger than the picture when a watermark frames it */
    public synchronized Surface start(boolean withAudio, int photoAspectRatio, int wantW, int wantH)
            throws Exception {
        stop();

        activeAspectRatio = photoAspectRatio;

        videoCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        int encW = wantW;
        int encH = wantH;
        landscapeRotated = false;
        try {
            MediaCodecInfo.VideoCapabilities vc = videoCodec.getCodecInfo()
                    .getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).getVideoCapabilities();
            if (!vc.isSizeSupported(encW, encH) && encW != encH && vc.isSizeSupported(encH, encW)) {
                encW = wantH;
                encH = wantW;
                landscapeRotated = true;
            }
        } catch (Exception ignored) {
        }
        actualWidth = encW;
        actualHeight = encH;

        MediaFormat vf = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, encW, encH);
        vf.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        vf.setInteger(MediaFormat.KEY_BIT_RATE, TARGET_BITRATE);
        vf.setInteger(MediaFormat.KEY_FRAME_RATE, TARGET_FPS);
        vf.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

        videoCodec.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        inputSurface = videoCodec.createInputSurface();
        videoCodec.start();

        synchronized (bufLock) {
            videoRing.clear();
            audioRing.clear();
            videoOutputFormat = null;
            audioOutputFormat = null;
        }
        startEpochNs = System.nanoTime();
        running = true;

        if (withAudio) {
            startAudioRing();
        }
        return inputSurface;
    }

    public boolean isRunning() {
        return running;
    }

    public int getActiveAspectRatio() {
        return activeAspectRatio;
    }

    public int getActualWidth() {
        return actualWidth;
    }

    public int getActualHeight() {
        return actualHeight;
    }

    public boolean isLandscapeRotated() {
        return landscapeRotated;
    }

    public long getStartEpochNs() {
        return startEpochNs;
    }

    /** Called on GL thread right after swapBuffers on the Live Photo encoder surface */
    public void drainVideo() {
        MediaCodec vc = videoCodec;
        if (!running || vc == null) return;
        try {
            while (running) {
                int outIdx = vc.dequeueOutputBuffer(vInfo, 0);
                if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    break;
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    synchronized (bufLock) {
                        videoOutputFormat = vc.getOutputFormat();
                    }
                } else if (outIdx >= 0) {
                    ByteBuffer outBuf = vc.getOutputBuffer(outIdx);
                    if (outBuf != null && vInfo.size > 0 && (vInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        byte[] copy = new byte[vInfo.size];
                        outBuf.position(vInfo.offset);
                        outBuf.limit(vInfo.offset + vInfo.size);
                        outBuf.get(copy);
                        EncodedSample sample = new EncodedSample(copy, vInfo.presentationTimeUs, vInfo.flags);
                        synchronized (bufLock) {
                            videoRing.addLast(sample);
                            trimRingLocked(videoRing, sample.ptsUs);
                        }
                    }
                    vc.releaseOutputBuffer(outIdx, false);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "drainVideo skipped", e);
        }
    }

    @SuppressLint("MissingPermission")
    private void startAudioRing() {
        try {
            int sampleRate = 44100;
            int minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (minBuf <= 0) return;
            audioRecord = new AudioRecord(
                    MediaRecorder.AudioSource.CAMCORDER,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(minBuf * 2, 8192));
            if (audioRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                audioRecord.release();
                audioRecord = null;
                return;
            }
            MediaFormat af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1);
            af.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            af.setInteger(MediaFormat.KEY_BIT_RATE, 64_000);
            af.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 8192);
            audioCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            audioCodec.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            audioCodec.start();
            audioRecord.startRecording();

            audioThread = new Thread(this::audioLoop, "CineZoomLiveAudio");
            audioThread.start();
        } catch (Exception e) {
            Log.w(TAG, "Live Photo audio disabled", e);
            releaseAudioQuietly();
        }
    }

    private void audioLoop() {
        byte[] pcm = new byte[2048];
        MediaCodec.BufferInfo aInfo = new MediaCodec.BufferInfo();
        while (running && audioRecord != null && audioCodec != null) {
            try {
                int read = audioRecord.read(pcm, 0, pcm.length);
                if (read > 0) {
                    int inIdx = audioCodec.dequeueInputBuffer(5000);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = audioCodec.getInputBuffer(inIdx);
                        if (inBuf != null) {
                            inBuf.clear();
                            inBuf.put(pcm, 0, Math.min(read, inBuf.capacity()));
                            long ptsUs = Math.max(0L, (System.nanoTime() - startEpochNs) / 1000L);
                            audioCodec.queueInputBuffer(inIdx, 0, Math.min(read, inBuf.capacity()), ptsUs, 0);
                        }
                    }
                }
                while (running && audioCodec != null) {
                    int outIdx = audioCodec.dequeueOutputBuffer(aInfo, 0);
                    if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) break;
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        synchronized (bufLock) {
                            audioOutputFormat = audioCodec.getOutputFormat();
                        }
                    } else if (outIdx >= 0) {
                        ByteBuffer outBuf = audioCodec.getOutputBuffer(outIdx);
                        if (outBuf != null && aInfo.size > 0 && (aInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            byte[] copy = new byte[aInfo.size];
                            outBuf.position(aInfo.offset);
                            outBuf.limit(aInfo.offset + aInfo.size);
                            outBuf.get(copy);
                            EncodedSample s = new EncodedSample(copy, aInfo.presentationTimeUs, aInfo.flags);
                            synchronized (bufLock) {
                                audioRing.addLast(s);
                                trimRingLocked(audioRing, s.ptsUs);
                            }
                        }
                        audioCodec.releaseOutputBuffer(outIdx, false);
                    }
                }
            } catch (Exception e) {
                break;
            }
        }
    }

    private static void trimRingLocked(ArrayDeque<EncodedSample> ring, long newestPtsUs) {
        long cutoff = newestPtsUs - MAX_BUFFER_SPAN_US;
        while (ring.size() > 120) {
            EncodedSample head = ring.peekFirst();
            if (head == null || head.ptsUs >= cutoff) break;
            ring.pollFirst();
        }
    }

    /**
     * Begins a Live Photo capture right at the moment the user taps Shutter.
     * Waits POST_SHUTTER_MS (~1.1s) in background so the clip contains ~1.3s before + ~1.1s after shutter!
     */
    public CaptureTicket triggerCapture(int deviceRotationDeg, long delayNs) {
        final CaptureTicket ticket = new CaptureTicket(startEpochNs, delayNs);
        if (!running) {
            ticket.complete(null);
            return ticket;
        }
        final long shutterPtsUs = Math.max(0L, (System.nanoTime() - startEpochNs) / 1000L);
        final int baseHint = ((deviceRotationDeg % 360) + 360) % 360;
        final int orientHint = landscapeRotated ? ((baseHint + 90) % 360) : baseHint;

        new Thread(() -> {
            try {
                Thread.sleep(POST_SHUTTER_MS);
            } catch (InterruptedException ignored) {
            }
            CaptureResultData res = snapshotAndMux(shutterPtsUs, orientHint, ticket);
            ticket.complete(res);
        }, "CineZoomLiveMux").start();

        return ticket;
    }

    private CaptureResultData snapshotAndMux(long shutterPtsUs, int orientHint, CaptureTicket ticket) {
        MediaFormat vFmt;
        MediaFormat aFmt;
        List<EncodedSample> vSnap;
        List<EncodedSample> aSnap;

        synchronized (bufLock) {
            vFmt = videoOutputFormat;
            aFmt = audioOutputFormat;
            if (vFmt == null || videoRing.size() < 8) {
                return null;
            }
            vSnap = new ArrayList<>(videoRing);
            aSnap = (aFmt != null && !audioRing.isEmpty()) ? new ArrayList<>(audioRing) : null;
        }

        // Find the best IDR keyframe ~1.0s-1.5s before shutter (or earliest keyframe available)
        long idealStartUs = Math.max(0L, shutterPtsUs - PRE_SHUTTER_TARGET_US);
        int startIdx = -1;
        for (int i = 0; i < vSnap.size(); i++) {
            EncodedSample s = vSnap.get(i);
            if ((s.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) {
                if (startIdx < 0 || s.ptsUs <= idealStartUs) {
                    startIdx = i;
                } else {
                    break;
                }
            }
        }
        if (startIdx < 0) return null;

        long endCutoffUs = shutterPtsUs + (POST_SHUTTER_MS * 1000L) + 120_000L;
        long basePtsUs = vSnap.get(startIdx).ptsUs;
        ticket.clipStartUs = basePtsUs;
        List<EncodedSample> clipVideo = new ArrayList<>();
        long lastVPts = -1L;
        for (int i = startIdx; i < vSnap.size(); i++) {
            EncodedSample s = vSnap.get(i);
            if (s.ptsUs > endCutoffUs && clipVideo.size() > 20) break;
            long rel = Math.max(0L, s.ptsUs - basePtsUs);
            if (rel <= lastVPts) rel = lastVPts + 1000L;
            lastVPts = rel;
            clipVideo.add(new EncodedSample(s.data, rel, s.flags));
        }
        if (clipVideo.size() < 6) return null;

        long endAbsUs = basePtsUs + lastVPts;
        List<EncodedSample> clipAudio = new ArrayList<>();
        if (aSnap != null) {
            long lastAPts = -1L;
            for (EncodedSample s : aSnap) {
                if (s.ptsUs >= basePtsUs && s.ptsUs <= endAbsUs) {
                    long rel = Math.max(0L, s.ptsUs - basePtsUs);
                    if (rel <= lastAPts) rel = lastAPts + 1000L;
                    lastAPts = rel;
                    clipAudio.add(new EncodedSample(s.data, rel, s.flags));
                }
            }
        }

        File tmpMp4 = new File(context.getCacheDir(), "live_tmp_" + System.nanoTime() + ".mp4");
        MediaMuxer muxer = null;
        try {
            muxer = new MediaMuxer(tmpMp4.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            muxer.setOrientationHint(orientHint);
            int vTrack = muxer.addTrack(vFmt);
            int aTrack = (aFmt != null && !clipAudio.isEmpty()) ? muxer.addTrack(aFmt) : -1;
            muxer.start();

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            for (EncodedSample s : clipVideo) {
                info.offset = 0;
                info.size = s.data.length;
                info.presentationTimeUs = s.ptsUs;
                info.flags = s.flags;
                muxer.writeSampleData(vTrack, ByteBuffer.wrap(s.data), info);
            }
            if (aTrack >= 0) {
                for (EncodedSample s : clipAudio) {
                    info.offset = 0;
                    info.size = s.data.length;
                    info.presentationTimeUs = s.ptsUs;
                    info.flags = s.flags;
                    muxer.writeSampleData(aTrack, ByteBuffer.wrap(s.data), info);
                }
            }
            muxer.stop();
            muxer.release();
            muxer = null;

            byte[] mp4Bytes = readAllBytes(tmpMp4);
            if (mp4Bytes == null || mp4Bytes.length < 4096) return null;
            long presUs = Math.max(0L, Math.min(lastVPts, shutterPtsUs - basePtsUs));
            return new CaptureResultData(mp4Bytes, presUs, lastVPts);
        } catch (Exception e) {
            Log.e(TAG, "snapshotAndMux failed", e);
            return null;
        } finally {
            if (muxer != null) {
                try { muxer.release(); } catch (Exception ignored) {}
            }
            if (tmpMp4.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tmpMp4.delete();
            }
        }
    }

    public synchronized void stop() {
        running = false;
        releaseAudioQuietly();
        if (videoCodec != null) {
            try { videoCodec.stop(); } catch (Exception ignored) {}
            try { videoCodec.release(); } catch (Exception ignored) {}
            videoCodec = null;
        }
        if (inputSurface != null) {
            try { inputSurface.release(); } catch (Exception ignored) {}
            inputSurface = null;
        }
        synchronized (bufLock) {
            videoRing.clear();
            audioRing.clear();
            videoOutputFormat = null;
            audioOutputFormat = null;
        }
    }

    private void releaseAudioQuietly() {
        if (audioRecord != null) {
            try { audioRecord.stop(); } catch (Exception ignored) {}
        }
        if (audioThread != null) {
            try { audioThread.join(200); } catch (InterruptedException ignored) {}
            audioThread = null;
        }
        if (audioRecord != null) {
            try { audioRecord.release(); } catch (Exception ignored) {}
            audioRecord = null;
        }
        if (audioCodec != null) {
            try { audioCodec.stop(); } catch (Exception ignored) {}
            try { audioCodec.release(); } catch (Exception ignored) {}
            audioCodec = null;
        }
    }

    // ==================== Standards-Compliant Motion Photo Packager & Extractor ====================

    /**
     * Packages a standard JPEG + MP4 clip into a single Google/Android Motion Photo (.jpg)
     * with both Motion Photo v1 (Container:Directory) and MicroVideo v1 (MicroVideoOffset) XMP metadata.
     */
    public static byte[] packageMotionPhotoJpeg(byte[] jpegBytes, byte[] mp4Bytes, long presentationTimestampUs) {
        if (jpegBytes == null || jpegBytes.length < 4 || mp4Bytes == null || mp4Bytes.length < 256) {
            return jpegBytes;
        }
        if ((jpegBytes[0] & 0xFF) != 0xFF || (jpegBytes[1] & 0xFF) != 0xD8) {
            return jpegBytes;
        }

        String xmpXml =
                "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\" x:xmptk=\"CineZoom\">\n" +
                " <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n" +
                "  <rdf:Description rdf:about=\"\"\n" +
                "    xmlns:GCamera=\"http://ns.google.com/photos/1.0/camera/\"\n" +
                "    xmlns:Container=\"http://ns.google.com/photos/1.0/container/\"\n" +
                "    xmlns:Item=\"http://ns.google.com/photos/1.0/container/item/\"\n" +
                "    GCamera:MotionPhoto=\"1\"\n" +
                "    GCamera:MotionPhotoVersion=\"1\"\n" +
                "    GCamera:MotionPhotoPresentationTimestampUs=\"" + presentationTimestampUs + "\"\n" +
                "    GCamera:MicroVideo=\"1\"\n" +
                "    GCamera:MicroVideoVersion=\"1\"\n" +
                "    GCamera:MicroVideoOffset=\"" + mp4Bytes.length + "\"\n" +
                "    GCamera:MicroVideoPresentationTimestampUs=\"" + presentationTimestampUs + "\">\n" +
                "   <Container:Directory>\n" +
                "    <rdf:Seq>\n" +
                "     <rdf:li rdf:parseType=\"Resource\">\n" +
                "      <Container:Item Item:Mime=\"image/jpeg\" Item:Semantic=\"Primary\" Item:Length=\"0\" Item:Padding=\"0\"/>\n" +
                "     </rdf:li>\n" +
                "     <rdf:li rdf:parseType=\"Resource\">\n" +
                "      <Container:Item Item:Mime=\"video/mp4\" Item:Semantic=\"MotionPhoto\" Item:Length=\"" + mp4Bytes.length + "\" Item:Padding=\"0\"/>\n" +
                "     </rdf:li>\n" +
                "    </rdf:Seq>\n" +
                "   </Container:Directory>\n" +
                "  </rdf:Description>\n" +
                " </rdf:RDF>\n" +
                "</x:xmpmeta>";

        byte[] ns = "http://ns.adobe.com/xap/1.0/\0".getBytes(StandardCharsets.US_ASCII);
        byte[] xmpBody = xmpXml.getBytes(StandardCharsets.UTF_8);
        int payloadLen = ns.length + xmpBody.length + 2; // +2 for JPEG segment length field
        if (payloadLen > 65530) return jpegBytes;

        // Insert right after APP0 / APP1 (EXIF) so EXIF header stays first per JPEG spec
        int insertPos = 2;
        while (insertPos + 4 <= jpegBytes.length && (jpegBytes[insertPos] & 0xFF) == 0xFF) {
            int marker = jpegBytes[insertPos + 1] & 0xFF;
            if (marker == 0xE0 || marker == 0xE1) {
                int segLen = ((jpegBytes[insertPos + 2] & 0xFF) << 8) | (jpegBytes[insertPos + 3] & 0xFF);
                if (segLen < 2 || insertPos + 2 + segLen > jpegBytes.length) break;
                insertPos += 2 + segLen;
            } else {
                break;
            }
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream(jpegBytes.length + payloadLen + 2 + mp4Bytes.length);
        out.write(jpegBytes, 0, insertPos);
        out.write(0xFF);
        out.write(0xE1);
        out.write((payloadLen >> 8) & 0xFF);
        out.write(payloadLen & 0xFF);
        out.write(ns, 0, ns.length);
        out.write(xmpBody, 0, xmpBody.length);
        out.write(jpegBytes, insertPos, jpegBytes.length - insertPos);
        out.write(mp4Bytes, 0, mp4Bytes.length);
        return out.toByteArray();
    }

    /**
     * Extracts the embedded Motion Photo MP4 clip from a JPEG into a cached temp file (returns null if normal photo).
     */
    public static File extractEmbeddedMp4(Context ctx, Uri uri, long mediaId) {
        if (ctx == null || uri == null) return null;
        File cached = new File(ctx.getCacheDir(), "live_play_" + mediaId + ".mp4");
        if (cached.exists() && cached.length() > 4096) {
            return cached;
        }
        try {
            byte[] all;
            try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
                if (is == null) return null;
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[32768];
                int n;
                long total = 0;
                while ((n = is.read(buf)) > 0) {
                    total += n;
                    if (total > 32L * 1024L * 1024L) return null;
                    bos.write(buf, 0, n);
                }
                all = bos.toByteArray();
            }
            if (all.length < 16384) return null;

            int mp4Len = parseMp4LengthFromXmp(all);
            int mp4Start = -1;
            if (mp4Len > 4096 && mp4Len < all.length - 1024) {
                int candidate = all.length - mp4Len;
                if (looksLikeMp4Ftyp(all, candidate)) {
                    mp4Start = candidate;
                }
            }
            if (mp4Start < 0) {
                // Fallback: scan for MP4 'ftyp' box header after JPEG EOI (0xFF 0xD9)
                for (int i = 1024; i < all.length - 12; i++) {
                    if (all[i + 4] == 'f' && all[i + 5] == 't' && all[i + 6] == 'y' && all[i + 7] == 'p') {
                        int boxSize = ((all[i] & 0xFF) << 24) | ((all[i + 1] & 0xFF) << 16)
                                | ((all[i + 2] & 0xFF) << 8) | (all[i + 3] & 0xFF);
                        if (boxSize >= 16 && boxSize <= 64) {
                            mp4Start = i;
                            break;
                        }
                    }
                }
            }
            if (mp4Start < 0) return null;

            int len = all.length - mp4Start;
            if (len < 4096) return null;
            try (FileOutputStream fos = new FileOutputStream(cached)) {
                fos.write(all, mp4Start, len);
            }
            return cached;
        } catch (Exception e) {
            Log.w(TAG, "extractEmbeddedMp4 skipped", e);
            return null;
        }
    }

    private static int parseMp4LengthFromXmp(byte[] data) {
        int scanLen = Math.min(data.length, 65536);
        String header = new String(data, 0, scanLen, StandardCharsets.ISO_8859_1);
        Matcher m1 = PAT_MICRO_OFFSET.matcher(header);
        if (m1.find()) {
            try { return Integer.parseInt(m1.group(1)); } catch (Exception ignored) {}
        }
        Matcher m2 = PAT_ITEM_LENGTH.matcher(header);
        if (m2.find()) {
            try { return Integer.parseInt(m2.group(1)); } catch (Exception ignored) {}
        }
        return -1;
    }

    private static boolean looksLikeMp4Ftyp(byte[] data, int off) {
        return off >= 0 && off + 8 < data.length
                && data[off + 4] == 'f' && data[off + 5] == 't'
                && data[off + 6] == 'y' && data[off + 7] == 'p';
    }

    private static byte[] readAllBytes(File f) {
        try (FileInputStream fis = new FileInputStream(f);
             ByteArrayOutputStream bos = new ByteArrayOutputStream((int) f.length())) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }
}
