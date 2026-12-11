package com.google.zxing.multi.qrcode

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.NotFoundException
import com.google.zxing.Result

class QRCodeMultiReader {
    fun decodeMultiple(image: BinaryBitmap, hints: Map<DecodeHintType, *>?): Array<Result> = throw NotFoundException()
}
