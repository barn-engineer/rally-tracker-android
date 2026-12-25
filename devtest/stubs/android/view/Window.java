package android.view; public abstract class Window { public void addFlags(int f){} public abstract View getDecorView(); public WindowInsetsController getInsetsController(){return null;} }
