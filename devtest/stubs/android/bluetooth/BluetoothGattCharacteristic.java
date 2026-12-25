package android.bluetooth; public class BluetoothGattCharacteristic { public static final int PROPERTY_NOTIFY=16, PROPERTY_INDICATE=32, PROPERTY_WRITE=8, PROPERTY_WRITE_NO_RESPONSE=4, WRITE_TYPE_DEFAULT=2, WRITE_TYPE_NO_RESPONSE=1;
 public int getProperties(){return 0;} public BluetoothGattDescriptor getDescriptor(java.util.UUID u){return null;} @Deprecated public byte[] getValue(){return null;} @Deprecated public boolean setValue(byte[] v){return true;}
 public void setWriteType(int t){} public BluetoothGattService getService(){return null;} public java.util.UUID getUuid(){return null;} }
