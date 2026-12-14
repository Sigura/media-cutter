package androidx.media3.common;
public final class ColorInfo {
  public final int colorSpace = 0;
  public final int colorRange = 0;
  public final int colorTransfer = 0;
  public static boolean isTransferHdr(ColorInfo colorInfo) { return false; }
}
