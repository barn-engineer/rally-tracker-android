package android.content.pm; import android.content.IntentSender; import java.io.*;
public class PackageInstaller { public static final String EXTRA_STATUS="android.content.pm.extra.STATUS", EXTRA_STATUS_MESSAGE="android.content.pm.extra.STATUS_MESSAGE";
 public static final int STATUS_PENDING_USER_ACTION=-1, STATUS_SUCCESS=0, STATUS_FAILURE=1;
 public int createSession(SessionParams p) throws IOException {return 0;} public Session openSession(int id) throws IOException {return null;}
 public static class SessionParams { public static final int MODE_FULL_INSTALL=1; public SessionParams(int m){} public void setAppPackageName(String p){} }
 public static class Session implements Closeable { public OutputStream openWrite(String n, long o, long l) throws IOException {return null;} public void fsync(OutputStream o) throws IOException {} public void commit(IntentSender s){} public void close(){} } }
