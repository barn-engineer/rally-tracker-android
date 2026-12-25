package android.view; public class KeyEvent { public static final int ACTION_DOWN=0, ACTION_UP=1, KEYCODE_HOME=3, KEYCODE_POWER=26, KEYCODE_UNKNOWN=0;
 public int getKeyCode(){return 0;} public int getAction(){return 0;} public int getRepeatCount(){return 0;} public int getDeviceId(){return 0;} public InputDevice getDevice(){return null;}
 public static String keyCodeToString(int c){return "KEYCODE_"+c;} }
