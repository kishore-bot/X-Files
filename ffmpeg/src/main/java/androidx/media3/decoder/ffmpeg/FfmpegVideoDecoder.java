package androidx.media3.decoder.ffmpeg;

import static com.google.common.base.Preconditions.checkNotNull;

import android.view.Surface;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.util.Util;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.SimpleDecoder;
import androidx.media3.decoder.VideoDecoderOutputBuffer;
import java.nio.ByteBuffer;

/**
 * Decodes MPEG-4 (DivX, Xvid) video with FFmpeg and draws it on a surface. Not part of Media3: its own FFmpeg
 * extension decodes audio only.
 */
/* package */ final class FfmpegVideoDecoder
    extends SimpleDecoder<DecoderInputBuffer, VideoDecoderOutputBuffer, FfmpegDecoderException> {

  // Results of videoDecode, as in ffmpeg/rust/src/video.rs and error.rs.
  private static final int NO_FRAME = 0;
  private static final int ERROR_INVALID_DATA = -1;

  /** Damaged packets are skipped, but a stream with nothing else must fail instead of staying black. */
  private static final int MAX_DAMAGED_PACKETS = 100;

  private final String codecName;

  // Used by the decode thread, and by release() once that thread has ended.
  private long decoder;
  private int damagedPackets;

  // Used by the playback thread only.
  private long window;
  @Nullable private Surface windowSurface;

  private volatile @C.VideoOutputMode int outputMode;

  FfmpegVideoDecoder(Format format, int numBuffers, int initialInputBufferSize)
      throws FfmpegDecoderException {
    super(new DecoderInputBuffer[numBuffers], new VideoDecoderOutputBuffer[numBuffers]);
    codecName = checkNotNull(FfmpegLibrary.getCodecName(checkNotNull(format.sampleMimeType)));
    decoder = videoOpen(codecName, getExtraData(format));
    if (decoder == 0) {
      // The superclass has started its thread already.
      super.release();
      throw new FfmpegDecoderException("Initialization failed.");
    }
    setInitialInputBufferSize(initialInputBufferSize);
  }

  @Override
  public String getName() {
    return "ffmpeg" + FfmpegLibrary.getVersion() + "-" + codecName;
  }

  void setOutputMode(@C.VideoOutputMode int outputMode) {
    this.outputMode = outputMode;
  }

  @Override
  protected DecoderInputBuffer createInputBuffer() {
    return new DecoderInputBuffer(
        DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT,
        FfmpegLibrary.getInputBufferPaddingSize());
  }

  @Override
  protected VideoDecoderOutputBuffer createOutputBuffer() {
    return new VideoDecoderOutputBuffer(this::releaseOutputBuffer);
  }

  @Override
  protected FfmpegDecoderException createUnexpectedDecodeException(Throwable error) {
    return new FfmpegDecoderException("Unexpected decode error", error);
  }

  @Override
  @Nullable
  protected FfmpegDecoderException decode(
      DecoderInputBuffer inputBuffer, VideoDecoderOutputBuffer outputBuffer, boolean reset) {
    if (reset) {
      videoFlush(decoder);
      damagedPackets = 0;
    }
    ByteBuffer input = Util.castNonNull(inputBuffer.data);
    boolean last = inputBuffer.isLastSample();
    int result = videoDecode(decoder, input, input.limit(), inputBuffer.timeUs, last);
    if (result == ERROR_INVALID_DATA) {
      if (++damagedPackets >= MAX_DAMAGED_PACKETS) {
        return new FfmpegDecoderException("The video stream is damaged.");
      }
      outputBuffer.shouldBeSkipped = true;
      return null;
    } else if (result < 0) {
      return new FfmpegDecoderException("Error decoding (see logcat).");
    }
    damagedPackets = 0;
    if (result == NO_FRAME) {
      outputBuffer.shouldBeSkipped = true;
      return null;
    }

    // B-frames come out later than their packets went in, so the frame has a time of its own.
    long timeUs = videoFrameTimeUs(decoder);
    outputBuffer.init(timeUs, outputMode, /* supplementalData= */ null);
    // Opening a video at its very end still shows its last picture.
    outputBuffer.shouldBeSkipped = !last && !isAtLeastOutputStartTimeUs(timeUs);
    if (outputBuffer.shouldBeSkipped) {
      return null;
    }
    int width = videoFrameWidth(decoder);
    int height = videoFrameHeight(decoder);
    int uvStride = (width + 1) / 2;
    if (!outputBuffer.initForYuvFrame(
        width, height, width, uvStride, VideoDecoderOutputBuffer.COLORSPACE_UNKNOWN)) {
      return new FfmpegDecoderException("The picture is too large.");
    }
    if (videoCopyFrame(decoder, checkNotNull(outputBuffer.data), width, uvStride) != 0) {
      return new FfmpegDecoderException("Error copying the picture (see logcat).");
    }
    Format format = inputBuffer.format;
    outputBuffer.format = format;
    if (format != null && format.pixelWidthHeightRatio > 0) {
      // The renderer reports this width as the video's size, and it has no other place for pixels that aren't square.
      // Drawing takes the real width from the stride.
      outputBuffer.width = Math.max(1, Math.round(width * format.pixelWidthHeightRatio));
    }
    return null;
  }

  /** Draws a frame. Called on the playback thread. The caller releases the buffer. */
  void renderToSurface(VideoDecoderOutputBuffer outputBuffer, Surface surface)
      throws FfmpegDecoderException {
    if (windowSurface != surface) {
      closeWindow();
      window = windowOpen(surface);
      windowSurface = surface;
    }
    boolean drawn =
        windowDraw(
            window,
            checkNotNull(outputBuffer.data),
            /* width= */ outputBuffer.yStride,
            outputBuffer.height,
            outputBuffer.yStride,
            outputBuffer.uvStride);
    // A surface that is being destroyed refuses frames. That is no reason to stop the sound.
    if (!drawn && surface.isValid()) {
      throw new FfmpegDecoderException("The picture could not be shown (see logcat).");
    }
  }

  @Override
  public void release() {
    super.release();
    closeWindow();
    videoClose(decoder);
    decoder = 0;
  }

  private void closeWindow() {
    windowClose(window);
    window = 0;
    windowSurface = null;
  }

  /** The stream headers of MP4 and MKV files. AVI keeps them in the video data itself. */
  @Nullable
  private static byte[] getExtraData(Format format) {
    int size = 0;
    for (byte[] part : format.initializationData) {
      size += part.length;
    }
    if (size == 0) {
      return null;
    }
    ByteBuffer all = ByteBuffer.allocate(size);
    for (byte[] part : format.initializationData) {
      all.put(part);
    }
    return all.array();
  }

  private static native long videoOpen(String codecName, @Nullable byte[] extraData);

  private static native int videoDecode(
      long decoder, ByteBuffer inputData, int inputSize, long timeUs, boolean last);

  private static native long videoFrameTimeUs(long decoder);

  private static native int videoFrameWidth(long decoder);

  private static native int videoFrameHeight(long decoder);

  private static native int videoCopyFrame(
      long decoder, ByteBuffer target, int yStride, int uvStride);

  private static native void videoFlush(long decoder);

  private static native void videoClose(long decoder);

  private static native long windowOpen(Surface surface);

  private static native boolean windowDraw(
      long window, ByteBuffer planes, int width, int height, int yStride, int uvStride);

  private static native void windowClose(long window);
}
