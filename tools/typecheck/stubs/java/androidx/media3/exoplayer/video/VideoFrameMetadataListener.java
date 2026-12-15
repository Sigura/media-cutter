package androidx.media3.exoplayer.video;
import android.media.MediaFormat;
import androidx.media3.common.Format;
public interface VideoFrameMetadataListener {
  void onVideoFrameAboutToBeRendered(long presentationTimeUs, long releaseTimeNs, Format format, MediaFormat mediaFormat);
}
