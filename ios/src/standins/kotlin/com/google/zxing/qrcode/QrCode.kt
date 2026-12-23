package com.google.zxing.qrcode

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.BitMatrix
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.NotFoundException
import com.google.zxing.Reader
import com.google.zxing.Result
import com.google.zxing.WriterException

class QRCodeReader : Reader {
    override fun decode(image: BinaryBitmap, hints: Map<DecodeHintType, *>?): Result = throw NotFoundException()
}

class QRCodeWriter {
    fun encode(contents: String, format: BarcodeFormat, width: Int, height: Int, hints: Map<EncodeHintType, *>? = null): BitMatrix = throw WriterException("QR codes are not ready on iOS yet")
}
