package com.nhs.callcapture.shell;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

/**
 * Encodes 48 kHz stereo PCM-16 frames to:
 * - M4A (AAC-LC 96 kbps in MPEG-4 container)
 * - AAC (AAC-LC 96 kbps raw ADTS stream)
 * - OGG / OPUS (Opus 40 kbps in Ogg container)
 * - WAV (uncompressed 48 kHz 16-bit stereo PCM)
 */
public final class AudioEncoder {

    public enum Format {
        M4A("m4a"),
        AAC("aac"),
        OGG("ogg"),
        WAV("wav");

        public final String ext;

        Format(String ext) {
            this.ext = ext;
        }

        public static Format parse(String raw) {
            if (raw == null || raw.trim().isEmpty()) {
                return M4A;
            }
            String norm = raw.trim().toLowerCase(Locale.ROOT);
            switch (norm) {
                case "m4a":
                    return M4A;
                case "aac":
                    return AAC;
                case "ogg":
                case "opus":
                    return OGG;
                case "wav":
                    return WAV;
                default:
                    System.err.println("[AudioEncoder] Unsupported format '" + raw + "'; falling back to m4a");
                    return M4A;
            }
        }
    }

    public static final int SAMPLE_RATE = 48000;
    public static final int CHANNELS = 2;
    public static final int AAC_BIT_RATE = 96000;
    public static final int OPUS_BIT_RATE = 40000;

    private final File outFile;
    private final Format format;
    private final boolean dropSilent;

    private final MediaCodec codec;
    private final MediaMuxer muxer;
    private final FileOutputStream adtsOut;
    private final RandomAccessFile wavOut;
    private final MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    private int trackIndex = -1;
    private boolean muxerStarted = false;
    private boolean wroteAnyData = false;
    private long totalFramesWritten = 0;
    private long wavDataBytes = 0;
    private int maxSampleAbs = 0;
    private boolean closed = false;
    private boolean droppedAsSilent = false;

    public AudioEncoder(File outFile) throws IOException {
        this(outFile, false, Format.M4A);
    }

    public AudioEncoder(File outFile, boolean dropSilent) throws IOException {
        this(outFile, dropSilent, Format.M4A);
    }

    public AudioEncoder(File outFile, boolean dropSilent, Format format) throws IOException {
        this.outFile = outFile;
        this.dropSilent = dropSilent;
        this.format = format;

        File parent = outFile.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }

        if (format == Format.WAV) {
            this.codec = null;
            this.muxer = null;
            this.adtsOut = null;
            this.wavOut = new RandomAccessFile(outFile, "rw");
            this.wavOut.setLength(0);
            writeWavHeader(this.wavOut, 0);
            return;
        }

        String mime = (format == Format.OGG) ? MediaFormat.MIMETYPE_AUDIO_OPUS : MediaFormat.MIMETYPE_AUDIO_AAC;
        MediaFormat mediaFormat = MediaFormat.createAudioFormat(mime, SAMPLE_RATE, CHANNELS);
        if (format == Format.OGG) {
            mediaFormat.setInteger(MediaFormat.KEY_BIT_RATE, OPUS_BIT_RATE);
        } else {
            mediaFormat.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            mediaFormat.setInteger(MediaFormat.KEY_BIT_RATE, AAC_BIT_RATE);
        }
        mediaFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);

        this.codec = MediaCodec.createEncoderByType(mime);
        this.codec.configure(mediaFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        this.codec.start();

        this.wavOut = null;
        if (format == Format.AAC) {
            this.muxer = null;
            this.adtsOut = new FileOutputStream(outFile);
        } else {
            int muxFmt = (format == Format.OGG)
                    ? MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG
                    : MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4;
            this.muxer = new MediaMuxer(outFile.getAbsolutePath(), muxFmt);
            this.adtsOut = null;
        }
    }

    public synchronized void writePcm(short[] samples, int sampleCount) {
        if (closed || sampleCount <= 0) {
            return;
        }

        for (int i = 0; i < sampleCount; i++) {
            short s = samples[i];
            int abs = (s == Short.MIN_VALUE) ? 32768 : Math.abs((int) s);
            if (abs > maxSampleAbs) {
                maxSampleAbs = abs;
            }
        }

        if (format == Format.WAV) {
            writeWavPcm(samples, sampleCount);
            return;
        }

        int offset = 0;
        while (offset < sampleCount) {
            int inputIdx = codec.dequeueInputBuffer(10_000);
            if (inputIdx < 0) {
                drain(false);
                continue;
            }
            ByteBuffer inputBuf = codec.getInputBuffer(inputIdx);
            if (inputBuf == null) {
                continue;
            }
            inputBuf.clear();
            inputBuf.order(ByteOrder.LITTLE_ENDIAN);

            int maxShorts = inputBuf.remaining() / 2;
            int chunkShorts = Math.min(maxShorts, sampleCount - offset);
            for (int i = 0; i < chunkShorts; i++) {
                inputBuf.putShort(samples[offset + i]);
            }

            long ptsUs = (totalFramesWritten * 1_000_000L) / SAMPLE_RATE;
            int framesInChunk = chunkShorts / CHANNELS;
            totalFramesWritten += framesInChunk;
            offset += chunkShorts;

            codec.queueInputBuffer(inputIdx, 0, chunkShorts * 2, ptsUs, 0);
            drain(false);
        }
    }

    private void writeWavPcm(short[] samples, int sampleCount) {
        try {
            byte[] bytes = new byte[sampleCount * 2];
            for (int i = 0; i < sampleCount; i++) {
                short s = samples[i];
                bytes[i * 2] = (byte) (s & 0xFF);
                bytes[i * 2 + 1] = (byte) ((s >>> 8) & 0xFF);
            }
            wavOut.write(bytes);
            wavDataBytes += bytes.length;
            totalFramesWritten += sampleCount / CHANNELS;
            wroteAnyData = true;
        } catch (IOException e) {
            System.err.println("[AudioEncoder] WAV write error: " + e.getMessage());
        }
    }

    private void drain(boolean endOfStream) {
        int eosTries = 0;
        while (true) {
            int outIdx = codec.dequeueOutputBuffer(bufferInfo, endOfStream ? 10_000 : 0);
            if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream || ++eosTries > 50) {
                    break;
                }
            } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (muxer != null && !muxerStarted) {
                    trackIndex = muxer.addTrack(codec.getOutputFormat());
                    muxer.start();
                    muxerStarted = true;
                }
            } else if (outIdx >= 0) {
                ByteBuffer outBuf = codec.getOutputBuffer(outIdx);
                if (outBuf != null && (bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && bufferInfo.size > 0) {
                    outBuf.position(bufferInfo.offset);
                    outBuf.limit(bufferInfo.offset + bufferInfo.size);
                    if (adtsOut != null) {
                        writeAdtsPacket(outBuf, bufferInfo.size);
                        wroteAnyData = true;
                    } else if (muxer != null) {
                        if (!muxerStarted) {
                            trackIndex = muxer.addTrack(codec.getOutputFormat());
                            muxer.start();
                            muxerStarted = true;
                        }
                        muxer.writeSampleData(trackIndex, outBuf, bufferInfo);
                        wroteAnyData = true;
                    }
                }
                codec.releaseOutputBuffer(outIdx, false);
                if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    break;
                }
            }
        }
    }

    private void writeAdtsPacket(ByteBuffer outBuf, int packetLen) {
        try {
            int frameLen = packetLen + 7;
            byte[] header = new byte[7];
            header[0] = (byte) 0xFF;
            header[1] = (byte) 0xF1;
            header[2] = (byte) ((1 << 6) | (3 << 2) | (CHANNELS >> 2));
            header[3] = (byte) (((CHANNELS & 3) << 6) | (frameLen >> 11));
            header[4] = (byte) ((frameLen & 0x7FF) >> 3);
            header[5] = (byte) (((frameLen & 7) << 5) | 0x1F);
            header[6] = (byte) 0xFC;
            adtsOut.write(header);

            byte[] payload = new byte[packetLen];
            outBuf.get(payload);
            adtsOut.write(payload);
        } catch (IOException e) {
            System.err.println("[AudioEncoder] ADTS write error: " + e.getMessage());
        }
    }

    private static void writeWavHeader(RandomAccessFile raf, long dataBytes) throws IOException {
        long byteRate = (long) SAMPLE_RATE * CHANNELS * 2;
        ByteBuffer hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        hdr.put("RIFF".getBytes("US-ASCII"));
        hdr.putInt((int) (36 + dataBytes));
        hdr.put("WAVE".getBytes("US-ASCII"));
        hdr.put("fmt ".getBytes("US-ASCII"));
        hdr.putInt(16);
        hdr.putShort((short) 1);
        hdr.putShort((short) CHANNELS);
        hdr.putInt(SAMPLE_RATE);
        hdr.putInt((int) byteRate);
        hdr.putShort((short) (CHANNELS * 2));
        hdr.putShort((short) 16);
        hdr.put("data".getBytes("US-ASCII"));
        hdr.putInt((int) dataBytes);
        raf.seek(0);
        raf.write(hdr.array());
    }

    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;

        if (format == Format.WAV) {
            try {
                writeWavHeader(wavOut, wavDataBytes);
                wavOut.close();
            } catch (Throwable ignored) {
            }
        } else {
            try {
                int inputIdx = codec.dequeueInputBuffer(50_000);
                if (inputIdx >= 0) {
                    long ptsUs = (totalFramesWritten * 1_000_000L) / SAMPLE_RATE;
                    codec.queueInputBuffer(inputIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                }
                drain(true);
            } catch (Throwable t) {
                System.err.println("[AudioEncoder] Error draining EOS: " + t.getMessage());
            }
            try {
                codec.stop();
            } catch (Throwable ignored) {
            }
            try {
                codec.release();
            } catch (Throwable ignored) {
            }
            if (adtsOut != null) {
                try {
                    adtsOut.flush();
                    adtsOut.close();
                } catch (Throwable ignored) {
                }
            }
            if (muxer != null) {
                try {
                    if (muxerStarted) {
                        muxer.stop();
                    }
                } catch (Throwable ignored) {
                }
                try {
                    muxer.release();
                } catch (Throwable ignored) {
                }
            }
        }

        boolean silent = dropSilent && maxSampleAbs < 32;
        if ((!wroteAnyData || silent) && outFile.exists()) {
            if (silent && wroteAnyData) {
                droppedAsSilent = true;
                System.out.println("[AudioEncoder] Dropping pure-silence recording (peak=" + maxSampleAbs + "): " + outFile.getName());
            }
            outFile.delete();
        }
    }

    public File getOutFile() {
        return outFile;
    }

    public Format getFormat() {
        return format;
    }

    public int getMaxSampleAbs() {
        return maxSampleAbs;
    }

    public long getDurationSeconds() {
        return totalFramesWritten / SAMPLE_RATE;
    }

    public long getDurationMs() {
        return (totalFramesWritten * 1000L) / SAMPLE_RATE;
    }

    public boolean wasDropped() {
        return droppedAsSilent || !outFile.exists();
    }
}
