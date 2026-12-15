package androidx.media3.effect;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.util.Size;
public abstract class BaseGlShaderProgram implements GlShaderProgram {
  public BaseGlShaderProgram(boolean useHighPrecisionColorComponents, int texturePoolCapacity) {}
  public abstract Size configure(int inputWidth, int inputHeight) throws VideoFrameProcessingException;
  public abstract void drawFrame(int inputTexId, long presentationTimeUs) throws VideoFrameProcessingException;
  public void flush() {}
  public void release() throws VideoFrameProcessingException {}
}
