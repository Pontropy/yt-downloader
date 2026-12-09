package com.pontropy.ytplayer.ui.settings

import com.journeyapps.barcodescanner.CaptureActivity

/**
 * Forces QR scanning into upright portrait orientation instead of zxing-android-embedded's
 * default sensorLandscape manifest orientation (which caused rotated/upside-down UI).
 */
class PortraitCaptureActivity : CaptureActivity()
