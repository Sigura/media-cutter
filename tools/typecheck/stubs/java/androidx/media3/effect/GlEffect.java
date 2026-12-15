package androidx.media3.effect;
public interface GlEffect extends androidx.media3.common.Effect {
  GlShaderProgram toGlShaderProgram(android.content.Context context, boolean useHdr) throws androidx.media3.common.VideoFrameProcessingException;
}
