package androidx.media3.transformer;
import androidx.annotation.Nullable;
public final class ExportResult {
  public static final int OPTIMIZATION_NONE = 0;
  public static final int OPTIMIZATION_SUCCEEDED = 1;
  public static final int CONVERSION_PROCESS_NA = 0;
  public static final int CONVERSION_PROCESS_TRANSCODED = 1;
  public static final int CONVERSION_PROCESS_TRANSMUXED = 2;
  public static final int CONVERSION_PROCESS_TRANSMUXED_AND_TRANSCODED = 3;
  public final long durationMs = 0;
  public final long fileSizeBytes = 0;
  public final int width = 0;
  public final int height = 0;
  public final int videoFrameCount = 0;
  @Nullable public final String videoMimeType = null;
  @Nullable public final String audioMimeType = null;
  public final int optimizationResult = 0;
  @Nullable public final ExportException exportException = null;
  public final int videoConversionProcess = 0;
  public final int audioConversionProcess = 0;
}
