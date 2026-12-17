package androidx.media3.common.audio;
public interface SpeedProvider {
  float getSpeed(long timeUs);
  long getNextSpeedChangeTimeUs(long timeUs);
}
