package com.dxrkfuture.usbhuskplayer.Utils

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.*
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build

class UsbAudioManager {
    companion object {
        const val ACTION_USB_PERMISSION = "com.dxrkfuture.usbhuskplayer.USB_PERMISSION"

        fun openDevice(usbDevice: UsbDevice): UsbDeviceConnection? {
            val context = AppContext.context ?: return null
            val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
            return usbManager.openDevice(usbDevice)
        }

        fun requestPermission(usbDevice: UsbDevice, context: Context) {
            val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager

            // Если доступ уже предоставлен системой — повторно запрашивать диалог не нужно
            if (usbManager.hasPermission(usbDevice)) {
                val intent = Intent(ACTION_USB_PERMISSION).apply {
                    setPackage(context.packageName)
                    putExtra(UsbManager.EXTRA_DEVICE, usbDevice)
                    putExtra(UsbManager.EXTRA_PERMISSION_GRANTED, true)
                }
                context.sendBroadcast(intent)
                return
            }

            val permissionIntent = Intent(ACTION_USB_PERMISSION).apply {
                setPackage(context.packageName)
            }

            // На Android 12+ (API 31+) PendingIntent ОБЯЗАН быть FLAG_MUTABLE,
            // иначе система не сможет добавить экстра-поля EXTRA_PERMISSION_GRANTED и EXTRA_DEVICE
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }

            val pendingIntent = PendingIntent.getBroadcast(
                context, 0, permissionIntent, flags
            )

            usbManager.requestPermission(usbDevice, pendingIntent)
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