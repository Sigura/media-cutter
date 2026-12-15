package androidx.media3.common.util;
public final class GlProgram {
  public GlProgram(String vertexShaderGlsl, String fragmentShaderGlsl) throws GlUtil.GlException {}
  public void use() throws GlUtil.GlException {}
  public void delete() throws GlUtil.GlException {}
  public void setBufferAttribute(String name, float[] values, int size) {}
  public void setSamplerTexIdUniform(String name, int texId, int texUnitIndex) {}
  public void setFloatUniform(String name, float value) {}
  public void bindAttributesAndUniforms() throws GlUtil.GlException {}
}
