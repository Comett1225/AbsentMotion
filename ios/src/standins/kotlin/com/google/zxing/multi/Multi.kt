package com.google.zxing.multi

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.NotFoundException
import com.google.zxing.Reader
import com.google.zxing.Result

open class GenericMultipleBarcodeReader(private val reader: Reader) {
    open fun decodeMultiple(image: BinaryBitmap, hints: Map<DecodeHintType, *>?): Array<Result> = arrayOf(reader.decode(image, hints))
}
