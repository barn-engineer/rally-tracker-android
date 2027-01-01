package android.app.admin; import android.content.ComponentName; import android.content.IntentFilter;
public class DevicePolicyManager { public static final int PERMISSION_GRANT_STATE_GRANTED=1, LOCK_TASK_FEATURE_NONE=0, LOCK_TASK_FEATURE_GLOBAL_ACTIONS=16;
 public boolean setPermissionGrantState(ComponentName a, String pkg, String perm, int state){return true;} public boolean isDeviceOwnerApp(String p){return false;} public void setLockTaskPackages(ComponentName a, String[] p){} public void setLockTaskFeatures(ComponentName a, int f){}
 public void addPersistentPreferredActivity(ComponentName a, IntentFilter f, ComponentName c){} public void clearPackagePersistentPreferredActivities(ComponentName a, String p){}
 public boolean setKeyguardDisabled(ComponentName a, boolean d){return true;} public boolean setStatusBarDisabled(ComponentName a, boolean d){return true;}
 public void setSystemUpdatePolicy(ComponentName a, SystemUpdatePolicy p){} public void setGlobalSetting(ComponentName a, String k, String v){}
 @Deprecated public void clearDeviceOwnerApp(String p){} }
