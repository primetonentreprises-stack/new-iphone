package app.prosensor.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.location.Location
import android.media.ExifInterface
import android.media.Image
import java.io.OutputStream

/** Writes unprocessed sensor data as a DNG file that photo editors can open. */
internal class DngWriter(private val manager: CameraManager) {

    fun write(out: OutputStream, image: Image, result: TotalCaptureResult, openId: String, rotation: Int, location: Location?) {
        DngCreator(sensorFor(image, result, openId), result).use { dng ->
            dng.setOrientation(
                when (rotation) {
                    90 -> ExifInterface.ORIENTATION_ROTATE_90
                    180 -> ExifInterface.ORIENTATION_ROTATE_180
                    270 -> ExifInterface.ORIENTATION_ROTATE_270
                    else -> ExifInterface.ORIENTATION_NORMAL
                }
            )
            location?.let { dng.setLocation(it) }
            dng.writeImage(out, image)
        }
    }

    /**
     * A logical camera can take the shot with any of its lenses. The color calibration in the file
     * must describe the sensor that was really used, and its size has to match the image.
     */
    private fun sensorFor(image: Image, result: TotalCaptureResult, openId: String): CameraCharacteristics {
        val logical = manager.getCameraCharacteristics(openId)
        val usedId = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID) ?: return logical
        val physical = try { manager.getCameraCharacteristics(usedId) } catch (e: IllegalArgumentException) { return logical }
        val size = physical.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        val area = physical.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)
        val fits = (size?.width == image.width && size.height == image.height) ||
            (area?.width() == image.width && area.height() == image.height)
        return if (fits) physical else logical
    }
}
