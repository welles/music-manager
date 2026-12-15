package dev.welles.musicmanager.ui

import android.content.Context
import android.util.Log
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Scans a QR code with Google's code scanner (Play services): no camera permission needed. Returns the code's text,
 * or null when the scan was cancelled. Without Play services it fails; the paste from the clipboard remains.
 */
suspend fun scanQrCode(context: Context): String? = suspendCancellableCoroutine { cont ->
    val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
    GmsBarcodeScanning.getClient(context, options).startScan()
        .addOnSuccessListener { cont.resume(it.rawValue) }
        .addOnCanceledListener { cont.resume(null) }
        .addOnFailureListener {
            // INTERNAL means the scanner returned without an error code: what leaving it by back looks like,
            // indistinguishable from a crash of the scanner. Treated as cancel, but logged.
            if ((it as? MlKitException)?.errorCode == MlKitException.INTERNAL) {
                Log.w("QrScanner", "Scanner returned without a code", it)
                cont.resume(null)
            } else cont.resumeWithException(it)
        }
}
