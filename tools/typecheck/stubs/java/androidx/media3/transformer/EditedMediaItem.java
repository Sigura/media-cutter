package androidx.media3.transformer;
import androidx.media3.common.MediaItem;
public final class EditedMediaItem {
  public final MediaItem mediaItem = null;
  public final boolean removeAudio = false;
  public final boolean removeVideo = false;
  public final boolean flattenForSlowMotion = false;
  public final long durationUs = 0;
  public final int frameRate = 0;
  public Builder buildUpon() { return null; }
  public static final class Builder {
    public Builder(MediaItem mediaItem) {}
    public Builder setRemoveAudio(boolean removeAudio) { return this; }
    public Builder setRemoveVideo(boolean removeVideo) { return this; }
    public Builder setFlattenForSlowMotion(boolean flattenForSlowMotion) { return this; }
    public Builder setDurationUs(long durationUs) { return this; }
    public Builder setFrameRate(int frameRate) { return this; }
    public Builder setEffects(Effects effects) { return this; }
    public EditedMediaItem build() { return null; }
  }
}
