package androidx.media3.transformer;
public final class VideoEncoderSettings {
  public static final VideoEncoderSettings DEFAULT = null;
  public final int bitrate = 0;
  public static final class Builder {
    public Builder() {}
    public Builder setBitrate(int bitrate) { return this; }
    public Builder setBitrateMode(int bitrateMode) { return this; }
    public VideoEncoderSettings build() { return null; }
  }
}
