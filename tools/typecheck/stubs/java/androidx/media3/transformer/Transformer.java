package androidx.media3.transformer;
import android.content.Context;
import androidx.media3.common.MediaItem;
public final class Transformer {
  public static final int PROGRESS_STATE_NOT_STARTED = 0;
  public static final int PROGRESS_STATE_WAITING_FOR_AVAILABILITY = 1;
  public static final int PROGRESS_STATE_AVAILABLE = 2;
  public static final int PROGRESS_STATE_UNAVAILABLE = 3;
  public Builder buildUpon() { return null; }
  public void addListener(Listener listener) {}
  public void removeListener(Listener listener) {}
  public void removeAllListeners() {}
  public void start(Composition composition, String path) {}
  public void start(EditedMediaItem editedMediaItem, String path) {}
  public void start(MediaItem mediaItem, String path) {}
  public int getProgress(ProgressHolder progressHolder) { return 0; }
  public void cancel() {}
  public void resume(Composition composition, String outputFilePath, String oldFilePath) {}
  public static final class Builder {
    public Builder(Context context) {}
    public Builder experimentalSetTrimOptimizationEnabled(boolean enabled) { return this; }
    public Builder setPortraitEncodingEnabled(boolean enabled) { return this; }
    public Builder setEnsureFileStartsOnVideoFrameEnabled(boolean enabled) { return this; }
    public Builder addListener(Listener listener) { return this; }
    public Builder removeListener(Listener listener) { return this; }
    public Builder removeAllListeners() { return this; }
    public Builder setUsePlatformDiagnostics(boolean enabled) { return this; }
    public Builder setEncoderFactory(Codec.EncoderFactory encoderFactory) { return this; }
    public Builder setVideoMimeType(String videoMimeType) { return this; }
    public Builder setMuxerFactory(Muxer.Factory muxerFactory) { return this; }
    public Transformer build() { return null; }
  }
  public interface Listener {
    default void onCompleted(Composition composition, ExportResult exportResult) {}
    default void onError(Composition composition, ExportResult exportResult, ExportException exportException) {}
    default void onFallbackApplied(Composition composition, TransformationRequest originalTransformationRequest, TransformationRequest fallbackTransformationRequest) {}
  }
}
