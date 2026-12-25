package android.os;
public class ParcelFileDescriptor implements java.io.Closeable {
    public static final int MODE_READ_ONLY = 0x10000000;
    public static ParcelFileDescriptor fromSocket(java.net.Socket s) { return new ParcelFileDescriptor(); }
    public static ParcelFileDescriptor open(java.io.File f, int mode) throws java.io.FileNotFoundException { return new ParcelFileDescriptor(); }
    public java.io.FileDescriptor getFileDescriptor() { return new java.io.FileDescriptor(); }
    public void close() throws java.io.IOException {}
}
