package dev.xferd.server

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

object Qr {
    fun bitmap(data: String, px: Int): Bitmap {
        val matrix = QRCodeWriter().encode(data, BarcodeFormat.QR_CODE, px, px,
            mapOf(EncodeHintType.MARGIN to 2))
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val row = IntArray(px)
        for (y in 0 until px) {
            for (x in 0 until px) {
                row[x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
            bmp.setPixels(row, 0, px, 0, y, px, 1)
        }
        return bmp
    }
}
