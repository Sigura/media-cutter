package androidx.media3.transformer;
import com.google.common.collect.ImmutableList;
import java.util.List;
public final class EditedMediaItemSequence {
  public final ImmutableList<EditedMediaItem> editedMediaItems = null;
  public final boolean isLooping = false;
  public EditedMediaItemSequence(EditedMediaItem editedMediaItem, EditedMediaItem... editedMediaItems) {}
  public EditedMediaItemSequence(List<EditedMediaItem> editedMediaItems) {}
  public EditedMediaItemSequence(List<EditedMediaItem> editedMediaItems, boolean isLooping) {}
  public static final class Builder {
    public Builder(EditedMediaItem... editedMediaItems) {}
    public Builder(List<EditedMediaItem> editedMediaItems) {}
    public Builder addItem(EditedMediaItem item) { return this; }
    public Builder addItems(EditedMediaItem... items) { return this; }
    public Builder addItems(List<EditedMediaItem> items) { return this; }
    public Builder addGap(long durationUs) { return this; }
    public Builder setIsLooping(boolean isLooping) { return this; }
    public EditedMediaItemSequence build() { return null; }
  }
}
