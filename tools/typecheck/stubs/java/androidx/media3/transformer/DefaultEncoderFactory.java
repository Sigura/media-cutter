package androidx.media3.transformer;
import android.content.Context;
public final class DefaultEncoderFactory implements Codec.EncoderFactory {
  public static final class Builder {
    public Builder(Context context) {}
    public Builder setRequestedVideoEncoderSettings(VideoEncoderSettings settings) { return this; }
    public Builder setEnableFallback(boolean enableFallback) { return this; }
    public DefaultEncoderFactory build() { return null; }
  }
}
