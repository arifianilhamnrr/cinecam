package id.ginkgo.cinezoom.media;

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

import java.nio.ByteBuffer;

import id.ginkgo.cinezoom.model.AppSettings;

/**
 * Hardware MediaCodec video encoder (H.264/HEVC) + AudioRecord AAC encoder -> MediaMuxer.
 * Exposes an Input Surface for GlVideoEngine so lens swaps mid-recording stay in one .mp4 file.
 */
public class VideoRecorder {
    private static final String TAG = "CineZoom.Recorder";

    private static final int AUDIO_SAMPLE_RATE = 48000;
    private static final int AUDIO_BITRATE = 192_000;

    private final Context context;
    private MediaStoreHelper.PendingFile pendingFile;
    private MediaMuxer muxer;
    private final Object muxerLock = new Object();

    private MediaCodec videoCodec;
    private Surface inputSurface;
    private int videoTrackIndex = -1;

    private MediaCodec audioCodec;
    private AudioRecord audioRecord;
    private int audioTrackIndex = -1;
    private boolean hasAudio = false;

    private boolean muxerStarted = false;
    private volatile boolean recording = false;
    private Thread audioThread;
    private long recordStartNs = 0L;
    private int actualWidth = 1080;
    private int actualHeight = 1920;
    private boolean landscapeRotated = false;

    public VideoRecorder(Context context) {
        this.context = context;
    }

    public Surface start(int width, int height, int fps, int codecMode, int orientationHint, boolean withAudio) throws Exception {
        String name = MediaStoreHelper.timestampName("VID", "mp4");
        pendingFile = MediaStoreHelper.createPendingVideo(context, name);

        String mime = (codecMode == AppSettings.CODEC_HEVC) ? MediaFormat.MIMETYPE_VIDEO_HEVC : MediaFormat.MIMETYPE_VIDEO_AVC;
        videoCodec = MediaCodec.createEncoderByType(mime);

        int encW = width;
        int encH = height;
        landscapeRotated = false;
        int finalOrientHint = orientationHint;
        try {
            MediaCodecInfo.VideoCapabilities vc = videoCodec.getCodecInfo().getCapabilitiesForType(mime).getVideoCapabilities();
            if (!vc.areSizeAndRateSupported(encW, encH, fps)) {
                // Hardware encoders (e.g. Snapdragon 665 4K & 1080p60) often require landscape buffers (1920x1080 / 3840x2160)!
                if (encW < encH && vc.areSizeAndRateSupported(encH, encW, fps)) {
                    int tmp = encW;
                    encW = encH;
                    encH = tmp;
                    landscapeRotated = true;
                    finalOrientHint = (orientationHint + 90) % 360;
                    Log.i(TAG, "Encoder requires landscape for " + width + "x" + height + "@" + fps
                            + " -> using " + encW + "x" + encH + " orientHint=" + finalOrientHint);
                } else if (!vc.isSizeSupported(encW, encH)) {
                    Log.w(TAG, "Encoder does not support " + encW + "x" + encH + ", falling back to 1080x1920");
                    encW = 1080;
                    encH = 1920;
                }
            }
        } catch (Exception ignored) {
        }
        actualWidth = encW;
        actualHeight = encH;

        int maxDim = Math.max(encW, encH);
        int bitrate;
        if (maxDim >= 3800) {
            bitrate = (codecMode == AppSettings.CODEC_HEVC) ? 26_000_000 : 36_000_000;
        } else if (maxDim <= 1300) {
            bitrate = (codecMode == AppSettings.CODEC_HEVC) ? 10_000_000 : 14_000_000;
        } else {
            if (fps >= 50) {
                bitrate = (codecMode == AppSettings.CODEC_HEVC) ? 20_000_000 : 26_000_000;
            } else {
                bitrate = (fps <= 24) ? 16_000_000 : 20_000_000;
                if (codecMode == AppSettings.CODEC_HEVC) bitrate = (int) (bitrate * 0.78f);
            }
        }

        MediaFormat vFormat = MediaFormat.createVideoFormat(mime, encW, encH);
        vFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        vFormat.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
        vFormat.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        vFormat.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        // Hint Qualcomm Venus hardware encoder to run at realtime low-latency clock (prevents 4K 17fps powersave throttling)
        vFormat.setInteger(MediaFormat.KEY_PRIORITY, 0);
        vFormat.setInteger(MediaFormat.KEY_OPERATING_RATE, fps);

        videoCodec.configure(vFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        inputSurface = videoCodec.createInputSurface();
        videoCodec.start();

        muxer = new MediaMuxer(pendingFile.pfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        muxer.setOrientationHint(finalOrientHint);

        videoTrackIndex = -1;
        audioTrackIndex = -1;
        muxerStarted = false;
        hasAudio = false;
        recordStartNs = System.nanoTime();
        recording = true;

        if (withAudio) {
            setupAudio();
        }

        return inputSurface;
    }

    private void setupAudio() {
        try {
            int channelCfg = AudioFormat.CHANNEL_IN_MONO;
            int minBuf = AudioRecord.getMinBufferSize(AUDIO_SAMPLE_RATE, channelCfg, AudioFormat.ENCODING_PCM_16BIT);
            if (minBuf <= 0) minBuf = 4096;

            audioRecord = new AudioRecord(
                    MediaRecorder.AudioSource.CAMCORDER,
                    AUDIO_SAMPLE_RATE,
                    channelCfg,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 4);
            if (audioRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                audioRecord.release();
                audioRecord = null;
                return;
            }

            MediaFormat aFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, AUDIO_SAMPLE_RATE, 1);
            aFormat.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            aFormat.setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE);
            aFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, minBuf * 2);

            audioCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            audioCodec.configure(aFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            audioCodec.start();

            hasAudio = true;
            final int readSize = minBuf;
            audioThread = new Thread(() -> runAudioLoop(readSize), "CineZoomAudio");
            audioThread.start();
        } catch (Exception e) {
            Log.w(TAG, "Audio setup failed, continuing video-only", e);
            hasAudio = false;
        }
    }

    private void runAudioLoop(int bufSize) {
        byte[] pcm = new byte[bufSize];
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long totalBytesWritten = 0L;
        try {
            audioRecord.startRecording();
            while (recording) {
                int read = audioRecord.read(pcm, 0, pcm.length);
                if (read > 0) {
                    int inIdx = audioCodec.dequeueInputBuffer(10_000);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = audioCodec.getInputBuffer(inIdx);
                        if (inBuf != null) {
                            inBuf.clear();
                            int toWrite = Math.min(read, inBuf.remaining());
                            inBuf.put(pcm, 0, toWrite);
                            long sampleCount = totalBytesWritten / 2L; // 16-bit mono = 2 bytes/sample
                            long ptsUs = (sampleCount * 1_000_000L) / AUDIO_SAMPLE_RATE;
                            totalBytesWritten += toWrite;
                            audioCodec.queueInputBuffer(inIdx, 0, toWrite, ptsUs, 0);
                        }
                    }
                }
                drainAudioEncoder(info, false);
            }
            // Send EOS to audio encoder
            int inIdx = audioCodec.dequeueInputBuffer(10_000);
            if (inIdx >= 0) {
                long sampleCount = totalBytesWritten / 2L;
                long ptsUs = (sampleCount * 1_000_000L) / AUDIO_SAMPLE_RATE;
                audioCodec.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            }
            drainAudioEncoder(info, true);
        } catch (Exception e) {
            Log.w(TAG, "Audio loop error", e);
        } finally {
            try {
                if (audioRecord != null) {
                    audioRecord.stop();
                    audioRecord.release();
                    audioRecord = null;
                }
            } catch (Exception ignored) {
            }
        }
    }

    /** Called on GL thread after swapping a frame into inputSurface */
    public void drainVideo(boolean endOfStream) {
        if (videoCodec == null) return;
        if (endOfStream) {
            try {
                videoCodec.signalEndOfInputStream();
            } catch (Exception ignored) {
            }
        }
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int eosTries = 0;
        while (true) {
            int outIdx;
            try {
                outIdx = videoCodec.dequeueOutputBuffer(info, endOfStream ? 15_000 : 0);
            } catch (Exception e) {
                break;
            }
            if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream || ++eosTries > 40) break;
            } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized (muxerLock) {
                    if (videoTrackIndex < 0 && muxer != null) {
                        videoTrackIndex = muxer.addTrack(videoCodec.getOutputFormat());
                        maybeStartMuxerLocked();
                    }
                }
            } else if (outIdx >= 0) {
                ByteBuffer outBuf = videoCodec.getOutputBuffer(outIdx);
                if (outBuf != null && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0) {
                    synchronized (muxerLock) {
                        if (muxerStarted && videoTrackIndex >= 0) {
                            outBuf.position(info.offset);
                            outBuf.limit(info.offset + info.size);
                            muxer.writeSampleData(videoTrackIndex, outBuf, info);
                        }
                    }
                }
                videoCodec.releaseOutputBuffer(outIdx, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    break;
                }
            }
        }
    }

    private void drainAudioEncoder(MediaCodec.BufferInfo info, boolean endOfStream) {
        if (audioCodec == null) return;
        int eosTries = 0;
        while (true) {
            int outIdx;
            try {
                outIdx = audioCodec.dequeueOutputBuffer(info, endOfStream ? 15_000 : 0);
            } catch (Exception e) {
                break;
            }
            if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream || ++eosTries > 40) break;
            } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized (muxerLock) {
                    if (audioTrackIndex < 0 && muxer != null) {
                        audioTrackIndex = muxer.addTrack(audioCodec.getOutputFormat());
                        maybeStartMuxerLocked();
                    }
                }
            } else if (outIdx >= 0) {
                ByteBuffer outBuf = audioCodec.getOutputBuffer(outIdx);
                if (outBuf != null && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0) {
                    synchronized (muxerLock) {
                        if (muxerStarted && audioTrackIndex >= 0) {
                            outBuf.position(info.offset);
                            outBuf.limit(info.offset + info.size);
                            muxer.writeSampleData(audioTrackIndex, outBuf, info);
                        }
                    }
                }
                audioCodec.releaseOutputBuffer(outIdx, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    break;
                }
            }
        }
    }

    private void maybeStartMuxerLocked() {
        if (muxerStarted) return;
        boolean ready = (videoTrackIndex >= 0) && (!hasAudio || audioTrackIndex >= 0);
        if (ready && muxer != null) {
            muxer.start();
            muxerStarted = true;
        }
    }

    public Uri stop() {
        recording = false;
        drainVideo(true);

        if (audioThread != null) {
            try {
                audioThread.join(1500);
            } catch (InterruptedException ignored) {
            }
            audioThread = null;
        }

        boolean ok = false;
        synchronized (muxerLock) {
            try {
                if (muxer != null) {
                    if (muxerStarted) {
                        muxer.stop();
                        ok = true;
                    }
                    muxer.release();
                    muxer = null;
                }
            } catch (Exception e) {
                Log.w(TAG, "Muxer stop error", e);
                ok = false;
            }
        }

        try {
            if (videoCodec != null) {
                videoCodec.stop();
                videoCodec.release();
                videoCodec = null;
            }
        } catch (Exception ignored) {
        }
        try {
            if (audioCodec != null) {
                audioCodec.stop();
                audioCodec.release();
                audioCodec = null;
            }
        } catch (Exception ignored) {
        }
        try {
            if (inputSurface != null) {
                inputSurface.release();
                inputSurface = null;
            }
        } catch (Exception ignored) {
        }

        Uri savedUri = null;
        if (pendingFile != null) {
            MediaStoreHelper.finalizePendingVideo(context, pendingFile, ok);
            if (ok) savedUri = pendingFile.uri;
            pendingFile = null;
        }
        return savedUri;
    }

    public boolean isRecording() {
        return recording;
    }

    public long getRecordStartNs() {
        return recordStartNs;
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
}
