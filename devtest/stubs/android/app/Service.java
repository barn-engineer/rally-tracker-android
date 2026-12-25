package android.app; import android.content.*; public abstract class Service extends ContextWrapper { public static final int START_STICKY=1, START_NOT_STICKY=2;
 public void onCreate(){} public int onStartCommand(Intent i, int f, int s){return 0;} public void onDestroy(){} public abstract android.os.IBinder onBind(Intent i);
 public final void startForeground(int id, Notification n){} public final void startForeground(int id, Notification n, int type){} public final void stopForeground(boolean r){} public final void stopSelf(){} }
