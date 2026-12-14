package androidx.media3.transformer;
public final class ExportException extends Exception {
  public static final int ERROR_CODE_IO_NETWORK_CONNECTION_FAILED = 2001;
  public static final int ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT = 2002;
  public static final int ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE = 2003;
  public static final int ERROR_CODE_IO_BAD_HTTP_STATUS = 2004;
  public static final int ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED = 2007;
  public static final int ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE = 2008;
  public static final int ERROR_CODE_UNSPECIFIED = 1000;
  public static final int ERROR_CODE_FAILED_RUNTIME_CHECK = 1001;
  public static final int ERROR_CODE_IO_UNSPECIFIED = 2000;
  public static final int ERROR_CODE_IO_FILE_NOT_FOUND = 2005;
  public static final int ERROR_CODE_IO_NO_PERMISSION = 2006;
  public static final int ERROR_CODE_DECODER_INIT_FAILED = 3001;
  public static final int ERROR_CODE_DECODING_FAILED = 3002;
  public static final int ERROR_CODE_DECODING_FORMAT_UNSUPPORTED = 3003;
  public static final int ERROR_CODE_ENCODER_INIT_FAILED = 4001;
  public static final int ERROR_CODE_ENCODING_FAILED = 4002;
  public static final int ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED = 4003;
  public static final int ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED = 5001;
  public static final int ERROR_CODE_AUDIO_PROCESSING_FAILED = 6001;
  public static final int ERROR_CODE_MUXING_FAILED = 7001;
  public static final int ERROR_CODE_MUXING_TIMEOUT = 7002;
  public static final int ERROR_CODE_MUXING_APPEND = 7003;
  public final int errorCode = 0;
  public final long timestampMs = 0;
  public static String getErrorCodeName(int errorCode) { return null; }
  public String getErrorCodeName() { return null; }
  public static ExportException createForUnexpected(Exception cause) { return null; }
}
