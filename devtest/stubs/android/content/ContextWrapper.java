package android.content; import java.io.File;
public class ContextWrapper extends Context { public Object getSystemService(String n){return null;} public Context getApplicationContext(){return null;} public File getFilesDir(){return null;} public File getCacheDir(){return null;} public File getExternalFilesDir(String t){return null;}
 public android.content.res.AssetManager getAssets(){return null;} public String getPackageName(){return null;} public android.content.pm.PackageManager getPackageManager(){return null;}
 public ComponentName startForegroundService(Intent i){return null;} public ComponentName startService(Intent i){return null;}
 public Intent registerReceiver(BroadcastReceiver r, IntentFilter f){return null;} public Intent registerReceiver(BroadcastReceiver r, IntentFilter f, int flags){return null;}
 public void unregisterReceiver(BroadcastReceiver r){} public int checkSelfPermission(String p){return 0;} }
