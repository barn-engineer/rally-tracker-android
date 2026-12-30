package android.content; import java.io.File;
public abstract class Context { public ContentResolver getContentResolver(){return null;} public android.content.res.Resources getResources(){return null;} public File getCacheDir(){return null;} public static final String USB_SERVICE="usb", LOCATION_SERVICE="location", CONNECTIVITY_SERVICE="c", WIFI_SERVICE="w", SENSOR_SERVICE="sensor", CLIPBOARD_SERVICE="clipboard", ACTIVITY_SERVICE="activity", DEVICE_POLICY_SERVICE="device_policy"; public static final int RECEIVER_NOT_EXPORTED=4;
 public abstract Object getSystemService(String n); public final <T> T getSystemService(Class<T> c){return null;}
 public abstract Context getApplicationContext(); public abstract File getFilesDir(); public abstract File getExternalFilesDir(String t);
 public abstract android.content.res.AssetManager getAssets(); public abstract String getPackageName();
 public abstract android.content.pm.PackageManager getPackageManager();
 public abstract ComponentName startForegroundService(Intent i); public abstract ComponentName startService(Intent i);
 public abstract Intent registerReceiver(BroadcastReceiver r, IntentFilter f); public abstract Intent registerReceiver(BroadcastReceiver r, IntentFilter f, int flags);
 public abstract void unregisterReceiver(BroadcastReceiver r); public abstract int checkSelfPermission(String p); public void startActivity(Intent i){} public boolean stopService(Intent i){return true;} }
