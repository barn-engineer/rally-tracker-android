package android.location; public class LocationManager { public static final String GPS_PROVIDER="gps"; public boolean isLocationEnabled(){return false;} public boolean isProviderEnabled(String p){return false;}
 public void requestLocationUpdates(String p, long t, float d, LocationListener l, android.os.Looper lp){} public void removeUpdates(LocationListener l){}
 public boolean addNmeaListener(OnNmeaMessageListener l, android.os.Handler h){return true;} public void removeNmeaListener(OnNmeaMessageListener l){}
 public boolean registerGnssStatusCallback(GnssStatus.Callback c, android.os.Handler h){return true;} public void unregisterGnssStatusCallback(GnssStatus.Callback c){} }
