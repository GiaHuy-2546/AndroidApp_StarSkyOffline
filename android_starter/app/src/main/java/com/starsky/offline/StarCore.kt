package com.starsky.offline

import android.content.res.AssetManager
import org.json.JSONArray
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

data class ProjectedStar(
    val sourceId: Long,
    val hip: Int,
    val name: String,
    val u: Float,
    val v: Float,
    val azimuthDeg: Float,
    val altitudeDeg: Float,
    val gMag: Float,
    val isDimmed: Boolean
)

data class Constellation(
    val iau: String,
    val nameEn: String,
    val nameLatin: String,
    val lines: List<List<Int>>
)

data class ProjectedLine(
    val u1: Float,
    val v1: Float,
    val u2: Float,
    val v2: Float
)

data class DeepSkyObject(
    val id: String,
    val name: String,
    val type: String,
    val raDeg: Double,
    val decDeg: Double,
    val mag: Float
)

data class ProjectedSpecialObject(
    val id: String,
    val name: String,
    val type: String,
    val u: Float,
    val v: Float,
    val azimuthDeg: Float,
    val altitudeDeg: Float
)

data class FinderGuidance(
    val label: String,
    val targetAzimuthDeg: Float,
    val targetAltitudeDeg: Float,
    val deltaAzimuthDeg: Float,   // positive = turn right, negative = turn left
    val deltaAltitudeDeg: Float,  // positive = tilt up, negative = tilt down
    val angularDistanceDeg: Float,
    val isInFrame: Boolean,
    val isAboveHorizon: Boolean,
    val screenU: Float,
    val screenV: Float,
    val arrowAngleRad: Float      // direction on screen from center toward target
)

data class DisplayFilter(
    val showBrightStars: Boolean = true,
    val showDimmedStars: Boolean = true,
    val showSun: Boolean = true,
    val showMoon: Boolean = true,
    val showPlanets: Boolean = true,
    val showGalaxies: Boolean = true,
    val showNebulae: Boolean = true,
    val showClusters: Boolean = true,
    val showBlackHoles: Boolean = true
)

data class SkyFrameResult(
    val stars: List<ProjectedStar>,
    val specialObjects: List<ProjectedSpecialObject>,
    val constellationLines: List<ProjectedLine>,
    val guidance: FinderGuidance?
)

/**
 * Pure-Kotlin offline astrometry & camera projection core.
 * Supports both Module 1 (Bắt sao: visible + dimmed stars) and Module 2 (Tìm sao).
 */
class StarCatalog private constructor(
    val count: Int,
    val refEpoch: Double,
    private val sourceIds: LongArray,
    private val hips: IntArray,
    private val names: Array<String>,
    private val raDeg: DoubleArray,
    private val decDeg: DoubleArray,
    private val pmRaMasYr: FloatArray,
    private val pmDecMasYr: FloatArray,
    val gMag: FloatArray
) {
    private val hipToIndex: HashMap<Int, Int> = HashMap<Int, Int>(16384).apply {
        for (i in 0 until count) {
            if (hips[i] > 0) put(hips[i], i)
        }
    }

    val namedStarIndices: List<Int> by lazy {
        (0 until count).filter { names[it].isNotEmpty() }
    }

    fun getStarName(index: Int): String = names[index]
    fun getStarMag(index: Int): Float = gMag[index]

    companion object {
        private const val DEG2RAD = Math.PI / 180.0
        private const val RAD2DEG = 180.0 / Math.PI
        private const val ARCSEC2RAD = Math.PI / (180.0 * 3600.0)
        private const val MAS2RAD = ARCSEC2RAD * 1e-3
        private const val TT_MINUS_UTC_DAYS = 69.184 / 86400.0
        private const val J2000_JD = 2451545.0

        fun loadFromAssets(assets: AssetManager, assetName: String = "stars_g8.bin"): StarCatalog {
            val bytes = assets.open(assetName).use { it.readBytes() }
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

            val magic = ByteArray(4)
            buf.get(magic)
            require(String(magic, Charsets.US_ASCII) == "STAR") { "Invalid star catalog header" }

            val version = buf.int
            require(version == 2) { "Unsupported catalog version: $version" }

            val count = buf.int
            val stringTableBytes = buf.int
            val refEpoch = buf.double

            val ids = LongArray(count)
            val hips = IntArray(count)
            val ra = DoubleArray(count)
            val dec = DoubleArray(count)
            val pmRa = FloatArray(count)
            val pmDec = FloatArray(count)
            val mag = FloatArray(count)
            val nameOffsets = IntArray(count)
            val nameLens = IntArray(count)

            for (i in 0 until count) {
                ids[i] = buf.long
                ra[i] = buf.double
                dec[i] = buf.double
                hips[i] = buf.int
                pmRa[i] = buf.float
                pmDec[i] = buf.float
                mag[i] = buf.float
                nameOffsets[i] = buf.short.toInt() and 0xFFFF
                nameLens[i] = buf.get().toInt() and 0xFF
                buf.get()
            }

            val strTable = ByteArray(stringTableBytes)
            buf.get(strTable)
            val names = Array(count) { i ->
                val len = nameLens[i]
                if (len > 0) String(strTable, nameOffsets[i], len, Charsets.UTF_8) else ""
            }
            return StarCatalog(count, refEpoch, ids, hips, names, ra, dec, pmRa, pmDec, mag)
        }

        fun loadConstellations(assets: AssetManager, assetName: String = "constellations.json"): List<Constellation> {
            val jsonText = assets.open(assetName).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val arr = JSONArray(jsonText)
            val list = ArrayList<Constellation>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val linesArr = obj.getJSONArray("lines")
                val lines = ArrayList<List<Int>>(linesArr.length())
                for (j in 0 until linesArr.length()) {
                    val poly = linesArr.getJSONArray(j)
                    val pts = ArrayList<Int>(poly.length())
                    for (k in 0 until poly.length()) {
                        val hip = poly.optInt(k, -1)
                        if (hip > 0) pts.add(hip)
                    }
                    if (pts.size >= 2) lines.add(pts)
                }
                list.add(
                    Constellation(
                        iau = obj.optString("iau"),
                        nameEn = obj.optString("name_en"),
                        nameLatin = obj.optString("name_latin"),
                        lines = lines
                    )
                )
            }
            return list
        }

        fun loadDeepSkyObjects(assets: AssetManager, assetName: String = "deep_sky.json"): List<DeepSkyObject> {
            val jsonText = assets.open(assetName).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val arr = JSONArray(jsonText)
            val list = ArrayList<DeepSkyObject>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    DeepSkyObject(
                        id = obj.getString("id"),
                        name = obj.getString("name"),
                        type = obj.getString("type"),
                        raDeg = obj.getDouble("ra_deg"),
                        decDeg = obj.getDouble("dec_deg"),
                        mag = obj.optDouble("mag", 99.0).toFloat()
                    )
                )
            }
            return list
        }
    }

    /**
     * Compute full sky frame for both Module 1 (Bắt sao) and Module 2 (Tìm sao & Thiên thể).
     */
    fun computeSkyFrame(
        utcMillis: Long,
        latDeg: Double,
        lonDeg: Double,
        rotationMatrixDeviceToEnu: FloatArray,
        camAzimuthDeg: Float,
        camAltitudeDeg: Float,
        viewWidth: Int,
        viewHeight: Int,
        hfovDeg: Double,
        visibleMagLimit: Float = 4.0f,
        maxMag: Float = 6.0f,
        displayFilter: DisplayFilter = DisplayFilter(),
        deepSkyObjects: List<DeepSkyObject> = emptyList(),
        targetStarIndex: Int? = null,
        targetConstellation: Constellation? = null,
        targetSolarBodyId: String? = null,
        targetDeepSky: DeepSkyObject? = null
    ): SkyFrameResult {
        val jdUtc = 2440587.5 + utcMillis / 86400000.0
        val jdTt = jdUtc + TT_MINUS_UTC_DAYS
        val tTt = (jdTt - J2000_JD) / 36525.0
        val jdRef = J2000_JD + (refEpoch - 2000.0) * 365.25
        val dtYears = (jdTt - jdRef) / 365.25

        val p = precessionMatrixJ2000(tTt)
        val gast = gastRadians(jdUtc, tTt)
        val lst = gast + lonDeg * DEG2RAD
        val cosLst = cos(lst)
        val sinLst = sin(lst)

        val latRad = latDeg * DEG2RAD
        val sinLat = sin(latRad)
        val cosLat = cos(latRad)

        val rx = rotationMatrixDeviceToEnu[0].toDouble()
        val ry = rotationMatrixDeviceToEnu[3].toDouble()
        val rz = rotationMatrixDeviceToEnu[6].toDouble()

        val dx = -rotationMatrixDeviceToEnu[1].toDouble()
        val dy = -rotationMatrixDeviceToEnu[4].toDouble()
        val dz = -rotationMatrixDeviceToEnu[7].toDouble()

        val fx = -rotationMatrixDeviceToEnu[2].toDouble()
        val fy = -rotationMatrixDeviceToEnu[5].toDouble()
        val fz = -rotationMatrixDeviceToEnu[8].toDouble()

        val focalPx = (viewWidth * 0.5) / tan(0.5 * hfovDeg * DEG2RAD)
        val cx = viewWidth * 0.5
        val cy = viewHeight * 0.5

        val effectiveMaxMag = when {
            displayFilter.showDimmedStars -> maxMag
            displayFilter.showBrightStars -> visibleMagLimit
            else -> -99.0f
        }
        val stars = ArrayList<ProjectedStar>(512)

        for (i in 0 until count) {
            val m = gMag[i]
            if (m > effectiveMaxMag) break
            val isDimmed = m > visibleMagLimit
            if (isDimmed && !displayFilter.showDimmedStars) continue
            if (!isDimmed && !displayFilter.showBrightStars) continue

            val enu = starEnuAtEpoch(i, dtYears, p, cosLst, sinLst, sinLat, cosLat)
            val altDeg = asin(enu[2].coerceIn(-1.0, 1.0)) * RAD2DEG
            if (altDeg <= 0.0) continue

            val zCam = enu[0] * fx + enu[1] * fy + enu[2] * fz
            if (zCam <= 0.05) continue

            val xCam = enu[0] * rx + enu[1] * ry + enu[2] * rz
            val yCam = enu[0] * dx + enu[1] * dy + enu[2] * dz

            val u = cx + focalPx * (xCam / zCam)
            val v = cy + focalPx * (yCam / zCam)
            if (u < 0.0 || u >= viewWidth || v < 0.0 || v >= viewHeight) continue

            var azDeg = atan2(enu[0], enu[1]) * RAD2DEG
            if (azDeg < 0.0) azDeg += 360.0

            stars.add(
                ProjectedStar(
                    sourceId = sourceIds[i],
                    hip = hips[i],
                    name = names[i],
                    u = u.toFloat(),
                    v = v.toFloat(),
                    azimuthDeg = azDeg.toFloat(),
                    altitudeDeg = altDeg.toFloat(),
                    gMag = m,
                    isDimmed = isDimmed
                )
            )
        }

        // Project Solar System bodies (Sun, Moon, Planets) & Deep Sky Objects
        val specialObjects = ArrayList<ProjectedSpecialObject>(32)
        val solarBodies = SolarSystem.computeAllBodies(jdTt, latDeg, lst)
        var targetSolarEnu: DoubleArray? = null
        var targetSolarLabel: String? = null

        for (body in solarBodies) {
            val enu = raDecDateToEnu(body.raDateDeg, body.decDateDeg, cosLst, sinLst, sinLat, cosLat)
            val isTarget = targetSolarBodyId != null && body.id == targetSolarBodyId
            if (isTarget) {
                targetSolarEnu = enu
                targetSolarLabel = body.name
            }
            val visibleByFilter = when (body.id) {
                "Sun" -> displayFilter.showSun
                "Moon" -> displayFilter.showMoon
                else -> displayFilter.showPlanets
            }
            if (!visibleByFilter && !isTarget) continue
            val altDeg = asin(enu[2].coerceIn(-1.0, 1.0)) * RAD2DEG
            if (altDeg <= -2.0) continue
            val zCam = enu[0] * fx + enu[1] * fy + enu[2] * fz
            if (zCam <= 0.05) continue
            val u = cx + focalPx * ((enu[0] * rx + enu[1] * ry + enu[2] * rz) / zCam)
            val v = cy + focalPx * ((enu[0] * dx + enu[1] * dy + enu[2] * dz) / zCam)
            if (u >= 0.0 && u < viewWidth && v >= 0.0 && v < viewHeight) {
                var azDeg = atan2(enu[0], enu[1]) * RAD2DEG
                if (azDeg < 0.0) azDeg += 360.0
                specialObjects.add(
                    ProjectedSpecialObject(body.id, body.name, body.type, u.toFloat(), v.toFloat(), azDeg.toFloat(), altDeg.toFloat())
                )
            }
        }

        var targetDsoEnu: DoubleArray? = null
        for (dso in deepSkyObjects) {
            val enu = raDecJ2000ToEnu(dso.raDeg, dso.decDeg, p, cosLst, sinLst, sinLat, cosLat)
            val isTarget = targetDeepSky != null && dso.id == targetDeepSky.id
            if (isTarget) {
                targetDsoEnu = enu
            }
            val visibleByFilter = when (dso.type) {
                "Thiên hà" -> displayFilter.showGalaxies
                "Tinh vân" -> displayFilter.showNebulae
                "Cụm sao" -> displayFilter.showClusters
                "Hố đen" -> displayFilter.showBlackHoles
                else -> true
            }
            if (!visibleByFilter && !isTarget) continue
            val altDeg = asin(enu[2].coerceIn(-1.0, 1.0)) * RAD2DEG
            if (altDeg <= 0.0) continue
            val zCam = enu[0] * fx + enu[1] * fy + enu[2] * fz
            if (zCam <= 0.05) continue
            val u = cx + focalPx * ((enu[0] * rx + enu[1] * ry + enu[2] * rz) / zCam)
            val v = cy + focalPx * ((enu[0] * dx + enu[1] * dy + enu[2] * dz) / zCam)
            if (u >= 0.0 && u < viewWidth && v >= 0.0 && v < viewHeight) {
                var azDeg = atan2(enu[0], enu[1]) * RAD2DEG
                if (azDeg < 0.0) azDeg += 360.0
                specialObjects.add(
                    ProjectedSpecialObject(dso.id, dso.name, dso.type, u.toFloat(), v.toFloat(), azDeg.toFloat(), altDeg.toFloat())
                )
            }
        }

        // Module 2: Project constellation stick-figure lines & build Finder guidance
        val projLines = ArrayList<ProjectedLine>()
        var guidance: FinderGuidance? = null

        if (targetSolarEnu != null && targetSolarLabel != null) {
            guidance = buildGuidance(
                label = targetSolarLabel,
                targetEnu = targetSolarEnu,
                camAzDeg = camAzimuthDeg,
                camAltDeg = camAltitudeDeg,
                rx = rx, ry = ry, rz = rz,
                dx = dx, dy = dy, dz = dz,
                fx = fx, fy = fy, fz = fz,
                cx = cx, cy = cy, focalPx = focalPx,
                viewWidth = viewWidth, viewHeight = viewHeight
            )
        } else if (targetDsoEnu != null && targetDeepSky != null) {
            guidance = buildGuidance(
                label = targetDeepSky.name,
                targetEnu = targetDsoEnu,
                camAzDeg = camAzimuthDeg,
                camAltDeg = camAltitudeDeg,
                rx = rx, ry = ry, rz = rz,
                dx = dx, dy = dy, dz = dz,
                fx = fx, fy = fy, fz = fz,
                cx = cx, cy = cy, focalPx = focalPx,
                viewWidth = viewWidth, viewHeight = viewHeight
            )
        } else if (targetConstellation != null) {
            var sumE = 0.0; var sumN = 0.0; var sumU = 0.0; var nPts = 0
            for (poly in targetConstellation.lines) {
                for (k in 0 until poly.size - 1) {
                    val idx1 = hipToIndex[poly[k]] ?: continue
                    val idx2 = hipToIndex[poly[k + 1]] ?: continue
                    val e1 = starEnuAtEpoch(idx1, dtYears, p, cosLst, sinLst, sinLat, cosLat)
                    val e2 = starEnuAtEpoch(idx2, dtYears, p, cosLst, sinLst, sinLat, cosLat)

                    sumE += e1[0]; sumN += e1[1]; sumU += e1[2]; nPts++

                    val z1 = e1[0] * fx + e1[1] * fy + e1[2] * fz
                    val z2 = e2[0] * fx + e2[1] * fy + e2[2] * fz
                    if (z1 > 0.05 && z2 > 0.05) {
                        val u1 = (cx + focalPx * ((e1[0] * rx + e1[1] * ry + e1[2] * rz) / z1)).toFloat()
                        val v1 = (cy + focalPx * ((e1[0] * dx + e1[1] * dy + e1[2] * dz) / z1)).toFloat()
                        val u2 = (cx + focalPx * ((e2[0] * rx + e2[1] * ry + e2[2] * rz) / z2)).toFloat()
                        val v2 = (cy + focalPx * ((e2[0] * dx + e2[1] * dy + e2[2] * dz) / z2)).toFloat()
                        projLines.add(ProjectedLine(u1, v1, u2, v2))
                    }
                }
            }
            if (nPts > 0) {
                val norm = sqrt(sumE * sumE + sumN * sumN + sumU * sumU)
                val centerEnu = doubleArrayOf(sumE / norm, sumN / norm, sumU / norm)
                guidance = buildGuidance(
                    label = "${targetConstellation.nameLatin} (${targetConstellation.iau})",
                    targetEnu = centerEnu,
                    camAzDeg = camAzimuthDeg,
                    camAltDeg = camAltitudeDeg,
                    rx = rx, ry = ry, rz = rz,
                    dx = dx, dy = dy, dz = dz,
                    fx = fx, fy = fy, fz = fz,
                    cx = cx, cy = cy, focalPx = focalPx,
                    viewWidth = viewWidth, viewHeight = viewHeight
                )
            }
        } else if (targetStarIndex != null && targetStarIndex in 0 until count) {
            val targetEnu = starEnuAtEpoch(targetStarIndex, dtYears, p, cosLst, sinLst, sinLat, cosLat)
            val label = if (names[targetStarIndex].isNotEmpty()) names[targetStarIndex] else "HIP ${hips[targetStarIndex]}"
            guidance = buildGuidance(
                label = label,
                targetEnu = targetEnu,
                camAzDeg = camAzimuthDeg,
                camAltDeg = camAltitudeDeg,
                rx = rx, ry = ry, rz = rz,
                dx = dx, dy = dy, dz = dz,
                fx = fx, fy = fy, fz = fz,
                cx = cx, cy = cy, focalPx = focalPx,
                viewWidth = viewWidth, viewHeight = viewHeight
            )
        }

        return SkyFrameResult(stars, specialObjects, projLines, guidance)
    }

    private fun raDecDateToEnu(
        raDateDeg: Double,
        decDateDeg: Double,
        cosLst: Double,
        sinLst: Double,
        sinLat: Double,
        cosLat: Double
    ): DoubleArray {
        val ra = raDateDeg * DEG2RAD
        val dec = decDateDeg * DEG2RAD
        val cosDec = cos(dec)
        val xEq = cosDec * cos(ra)
        val yEq = cosDec * sin(ra)
        val zEq = sin(dec)
        val xHa = cosLst * xEq + sinLst * yEq
        val yHa = sinLst * xEq - cosLst * yEq
        return doubleArrayOf(-yHa, -sinLat * xHa + cosLat * zEq, cosLat * xHa + sinLat * zEq)
    }

    private fun raDecJ2000ToEnu(
        raDegVal: Double,
        decDegVal: Double,
        p: DoubleArray,
        cosLst: Double,
        sinLst: Double,
        sinLat: Double,
        cosLat: Double
    ): DoubleArray {
        val ra = raDegVal * DEG2RAD
        val dec = decDegVal * DEG2RAD
        val cosDec = cos(dec)
        val ix = cosDec * cos(ra)
        val iy = cosDec * sin(ra)
        val iz = sin(dec)
        val xEq = p[0] * ix + p[1] * iy + p[2] * iz
        val yEq = p[3] * ix + p[4] * iy + p[5] * iz
        val zEq = p[6] * ix + p[7] * iy + p[8] * iz
        val xHa = cosLst * xEq + sinLst * yEq
        val yHa = sinLst * xEq - cosLst * yEq
        return doubleArrayOf(-yHa, -sinLat * xHa + cosLat * zEq, cosLat * xHa + sinLat * zEq)
    }

    private fun buildGuidance(
        label: String,
        targetEnu: DoubleArray,
        camAzDeg: Float,
        camAltDeg: Float,
        rx: Double, ry: Double, rz: Double,
        dx: Double, dy: Double, dz: Double,
        fx: Double, fy: Double, fz: Double,
        cx: Double, cy: Double, focalPx: Double,
        viewWidth: Int, viewHeight: Int
    ): FinderGuidance {
        var targetAz = atan2(targetEnu[0], targetEnu[1]) * RAD2DEG
        if (targetAz < 0.0) targetAz += 360.0
        val targetAlt = asin(targetEnu[2].coerceIn(-1.0, 1.0)) * RAD2DEG

        var dAz = targetAz - camAzDeg
        while (dAz > 180.0) dAz -= 360.0
        while (dAz < -180.0) dAz += 360.0
        val dAlt = targetAlt - camAltDeg

        val zCam = targetEnu[0] * fx + targetEnu[1] * fy + targetEnu[2] * fz
        val xCam = targetEnu[0] * rx + targetEnu[1] * ry + targetEnu[2] * rz
        val yCam = targetEnu[0] * dx + targetEnu[1] * dy + targetEnu[2] * dz

        val angDist = acos(zCam.coerceIn(-1.0, 1.0)) * RAD2DEG
        val arrowAngle = atan2(yCam, xCam).toFloat()

        var u = -1f; var v = -1f; var inFrame = false
        if (zCam > 0.05) {
            val pu = cx + focalPx * (xCam / zCam)
            val pv = cy + focalPx * (yCam / zCam)
            u = pu.toFloat(); v = pv.toFloat()
            inFrame = pu >= 0.0 && pu < viewWidth && pv >= 0.0 && pv < viewHeight
        }

        return FinderGuidance(
            label = label,
            targetAzimuthDeg = targetAz.toFloat(),
            targetAltitudeDeg = targetAlt.toFloat(),
            deltaAzimuthDeg = dAz.toFloat(),
            deltaAltitudeDeg = dAlt.toFloat(),
            angularDistanceDeg = angDist.toFloat(),
            isInFrame = inFrame,
            isAboveHorizon = targetAlt > 0.0,
            screenU = u,
            screenV = v,
            arrowAngleRad = arrowAngle
        )
    }

    private fun starEnuAtEpoch(
        i: Int,
        dtYears: Double,
        p: DoubleArray,
        cosLst: Double,
        sinLst: Double,
        sinLat: Double,
        cosLat: Double
    ): DoubleArray {
        val ra0 = raDeg[i] * DEG2RAD
        val dec0 = decDeg[i] * DEG2RAD
        val cosRa = cos(ra0); val sinRa = sin(ra0)
        val cosDec = cos(dec0); val sinDec = sin(dec0)

        val r0x = cosDec * cosRa; val r0y = cosDec * sinRa; val r0z = sinDec
        val muE = pmRaMasYr[i] * MAS2RAD * dtYears
        val muN = pmDecMasYr[i] * MAS2RAD * dtYears

        var ix = r0x - sinRa * muE - sinDec * cosRa * muN
        var iy = r0y + cosRa * muE - sinDec * sinRa * muN
        var iz = r0z + cosDec * muN
        val invNorm = 1.0 / sqrt(ix * ix + iy * iy + iz * iz)
        ix *= invNorm; iy *= invNorm; iz *= invNorm

        val xEq = p[0] * ix + p[1] * iy + p[2] * iz
        val yEq = p[3] * ix + p[4] * iy + p[5] * iz
        val zEq = p[6] * ix + p[7] * iy + p[8] * iz

        val xHa = cosLst * xEq + sinLst * yEq
        val yHa = sinLst * xEq - cosLst * yEq

        return doubleArrayOf(
            -yHa,
            -sinLat * xHa + cosLat * zEq,
            cosLat * xHa + sinLat * zEq
        )
    }

    private fun precessionMatrixJ2000(t: Double): DoubleArray {
        val t2 = t * t; val t3 = t2 * t
        val zeta = (2306.2181 * t + 0.30188 * t2 + 0.017998 * t3) * ARCSEC2RAD
        val z = (2306.2181 * t + 1.09468 * t2 + 0.018203 * t3) * ARCSEC2RAD
        val theta = (2004.3109 * t - 0.42665 * t2 - 0.041833 * t3) * ARCSEC2RAD

        val cz = cos(zeta); val sz = sin(zeta)
        val cz2 = cos(z); val sz2 = sin(z)
        val ct = cos(theta); val st = sin(theta)

        return doubleArrayOf(
            cz2 * ct * cz - sz2 * sz, -cz2 * ct * sz - sz2 * cz, -cz2 * st,
            sz2 * ct * cz + cz2 * sz, -sz2 * ct * sz + cz2 * cz, -sz2 * st,
            st * cz, -st * sz, ct
        )
    }

    private fun gastRadians(jdUtc: Double, tTt: Double): Double {
        val dUt1 = jdUtc - J2000_JD
        val tUt1 = dUt1 / 36525.0
        var gmstDeg = (280.46061837 + 360.98564736629 * dUt1 + 0.000387933 * tUt1 * tUt1 - (tUt1 * tUt1 * tUt1) / 38710000.0) % 360.0
        if (gmstDeg < 0.0) gmstDeg += 360.0

        val omega = (125.04452 - 1934.136261 * tTt) * DEG2RAD
        val lSun = (280.4665 + 36000.7698 * tTt) * DEG2RAD
        val lMoon = (218.3165 + 481267.8813 * tTt) * DEG2RAD

        val dPsiArcsec = -17.20 * sin(omega) - 1.32 * sin(2.0 * lSun) - 0.23 * sin(2.0 * lMoon)
        val eps0Rad = (23.439291 - 0.0130042 * tTt) * DEG2RAD
        val eqEquinoxDeg = (dPsiArcsec * cos(eps0Rad)) / 3600.0

        var gastDeg = (gmstDeg + eqEquinoxDeg) % 360.0
        if (gastDeg < 0.0) gastDeg += 360.0
        return gastDeg * DEG2RAD
    }
}
