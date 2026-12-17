package androidx.media3.effect;
public final class Presentation implements MatrixTransformation {
  public static final int LAYOUT_SCALE_TO_FIT = 0;
  public static final int LAYOUT_SCALE_TO_FIT_WITH_CROP = 1;
  public static final int LAYOUT_STRETCH_TO_FIT = 2;
  public static Presentation createForWidthAndHeight(int width, int height, int layout) { return null; }
  public Presentation copyWithTextureMinFilter(int glTextureMinFilter) { return null; }
  public GlShaderProgram toGlShaderProgram(android.content.Context context, boolean useHdr) { return null; }
}
