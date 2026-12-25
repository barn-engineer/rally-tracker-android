package com.hoho.android.usbserial.driver; public interface UsbSerialDriver { android.hardware.usb.UsbDevice getDevice(); java.util.List<UsbSerialPort> getPorts(); }
