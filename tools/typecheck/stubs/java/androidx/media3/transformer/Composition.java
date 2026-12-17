package androidx.media3.transformer;
import com.google.common.collect.ImmutableList;
import java.util.List;
public final class Composition {
  public static final int HDR_MODE_KEEP_HDR = 0;
  public final ImmutableList<EditedMediaItemSequence> sequences = null;
  public final boolean forceAudioTrack = false;
  public final boolean transmuxAudio = false;
  public final boolean transmuxVideo = false;
  public final int hdrMode = 0;
  public static final class Builder {
    public Builder(EditedMediaItemSequence sequence, EditedMediaItemSequence... sequences) {}
    public Builder(List<EditedMediaItemSequence> sequences) {}
    public Builder experimentalSetForceAudioTrack(boolean forceAudioTrack) { return this; }
    public Builder setTransmuxAudio(boolean transmuxAudio) { return this; }
    public Builder setTransmuxVideo(boolean transmuxVideo) { return this; }
    public Builder setHdrMode(int hdrMode) { return this; }
    public Builder setVideoCompositorSettings(androidx.media3.common.VideoCompositorSettings videoCompositorSettings) { return this; }
    public Composition build() { return null; }
  }
}
