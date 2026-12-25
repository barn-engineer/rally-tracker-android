package com.hoho.android.usbserial.driver; import java.io.IOException; public interface UsbSerialPort extends java.io.Closeable { int STOPBITS_1=1, PARITY_NONE=0;
 void open(android.hardware.usb.UsbDeviceConnection c) throws IOException; void setParameters(int baud, int dataBits, int stopBits, int parity) throws IOException;
 int read(byte[] dest, int timeout) throws IOException; void write(byte[] src, int timeout) throws IOException; void close() throws IOException; }
