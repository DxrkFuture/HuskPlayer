package com.dxrkfuture.alsaplayer.Utils

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.*
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class UsbAudioManager {
    companion object {
        private const val ACTION_USB_PERMISSION = "com.dxrkfuture.alsaplayer.USB_PERMISSION"

        private val usbHandles = mutableMapOf<String, Long>()
        private val mutex = Mutex()

        suspend fun storeUsbHandle(deviceId: String, handle: Long) {
            mutex.withLock {
                usbHandles[deviceId] = handle
            }
        }

        suspend fun getUsbHandleForDevice(deviceId: String): Long {
            return mutex.withLock {
                usbHandles[deviceId] ?: 0L
            }
        }

        suspend fun removeUsbHandle(deviceId: String) {
            mutex.withLock {
                usbHandles.remove(deviceId)
            }
        }

        fun openDevice(usbDevice: UsbDevice): UsbDeviceConnection? {
            val context = AppContext.context ?: return null
            val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
            return usbManager.openDevice(usbDevice)
        }

        fun requestPermission(usbDevice: UsbDevice, context: Context) {
            val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
            val permissionIntent = PendingIntent.getBroadcast(
                context, 0,
                Intent(ACTION_USB_PERMISSION),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    PendingIntent.FLAG_MUTABLE
                } else {
                    PendingIntent.FLAG_UPDATE_CURRENT
                }
            )
            usbManager.requestPermission(usbDevice, permissionIntent)
        }

        fun getBusNumber(usbDevice: UsbDevice): Int {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    val busNumberField = UsbDevice::class.java.getDeclaredField("mBusNumber")
                    busNumberField.isAccessible = true
                    busNumberField.get(usbDevice) as? Int ?: 0
                } else {
                    0
                }
            } catch (e: Exception) {
                0
            }
        }

        fun getDeviceAddress(usbDevice: UsbDevice): Int {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    val deviceAddressField = UsbDevice::class.java.getDeclaredField("mDeviceAddress")
                    deviceAddressField.isAccessible = true
                    deviceAddressField.get(usbDevice) as? Int ?: 0
                } else {
                    0
                }
            } catch (e: Exception) {
                0
            }
        }
    }
}

// Вспомогательный класс для доступа к контексту приложения
@SuppressLint("StaticFieldLeak")
object AppContext {
    var context: Context? = null

    fun init(context: Context) {
        this.context = context.applicationContext
    }
}