package androidx.media3.effect;
public interface GlShaderProgram {
  void flush();
  void release() throws androidx.media3.common.VideoFrameProcessingException;
}
