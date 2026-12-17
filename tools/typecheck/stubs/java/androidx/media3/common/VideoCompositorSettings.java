package androidx.media3.common;
public interface VideoCompositorSettings {
  androidx.media3.common.util.Size getOutputSize(java.util.List<androidx.media3.common.util.Size> inputSizes);
  OverlaySettings getOverlaySettings(int inputId, long presentationTimeUs);
}
