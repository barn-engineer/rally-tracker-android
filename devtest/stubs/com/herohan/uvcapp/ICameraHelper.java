package com.herohan.uvcapp; import android.hardware.usb.UsbDevice; import com.serenegiant.usb.Size; import java.util.List;
public interface ICameraHelper { void setStateCallback(StateCallback c); List<UsbDevice> getDeviceList(); void selectDevice(UsbDevice d); List<Size> getSupportedSizeList();
 Size getPreviewSize(); void addSurface(Object s, boolean r); void removeSurface(Object s); void openCamera(); void openCamera(Size s); void closeCamera();
 void startPreview(); void stopPreview(); void release();
 interface StateCallback { void onAttach(UsbDevice d); void onDeviceOpen(UsbDevice d, boolean f); void onCameraOpen(UsbDevice d); void onCameraClose(UsbDevice d);
  void onDeviceClose(UsbDevice d); void onDetach(UsbDevice d); void onCancel(UsbDevice d); } }