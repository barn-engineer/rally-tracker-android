package android.bluetooth; public class BluetoothGatt { public static final int GATT_SUCCESS=0;
 public boolean discoverServices(){return true;} public BluetoothGattService getService(java.util.UUID u){return null;} public java.util.List<BluetoothGattService> getServices(){return null;}
 public boolean setCharacteristicNotification(BluetoothGattCharacteristic c, boolean b){return true;} public boolean writeDescriptor(BluetoothGattDescriptor d){return true;}
 public boolean requestMtu(int m){return true;} public boolean writeCharacteristic(BluetoothGattCharacteristic c){return true;} public void disconnect(){} public void close(){} }
