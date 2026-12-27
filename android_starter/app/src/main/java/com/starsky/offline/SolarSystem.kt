package com.starsky.offline

import kotlin.math.*

data class CelestialBodyPosition(
    val id: String,
    val name: String,
    val type: String,
    val raDateDeg: Double,
    val decDateDeg: Double,
    val distanceAu: Double
)

/**
 * Pure-Kotlin offline ephemeris for Sun, Moon, and 7 major planets.
 * Based on Paul Schlyter's low-precision orbital elements (accuracy ~1-2 arcmin).
 */
object SolarSystem {
    private const val DEG2RAD = Math.PI / 180.0
    private const val RAD2DEG = 180.0 / Math.PI

    private fun rev(deg: Double): Double {
        val r = deg % 360.0
        return if (r < 0.0) r + 360.0 else r
    }

    private fun solveKepler(mDeg: Double, e: Double): Double {
        val mRad = rev(mDeg) * DEG2RAD
        var ea = mRad + e * sin(mRad) * (1.0 + e * cos(mRad))
        for (iter in 0 until 6) {
            val delta = (ea - e * sin(ea) - mRad) / (1.0 - e * cos(ea))
            ea -= delta
            if (abs(delta) < 1e-7) break
        }
        return ea
    }

    /** Compute geocentric equatorial (RA, Dec of date) for Sun, Moon, and 7 planets. */
    fun computeAllBodies(jdTt: Double, latDeg: Double, lstRad: Double): List<CelestialBodyPosition> {
        // Days since 2000 Jan 0.0 TT (JD 2451543.5)
        val d = jdTt - 2451543.5
        val obl = (23.4393 - 3.563e-7 * d) * DEG2RAD
        val cosObl = cos(obl)
        val sinObl = sin(obl)

        // 1. Sun (Earth's heliocentric position negated)
        val wSun = 282.9404 + 4.70935e-5 * d
        val eSun = 0.016709 - 1.151e-9 * d
        val mSun = rev(356.0470 + 0.9856002585 * d)
        val eaSun = solveKepler(mSun, eSun)
        val xvSun = cos(eaSun) - eSun
        val yvSun = sqrt(1.0 - eSun * eSun) * sin(eaSun)
        val vSun = atan2(yvSun, xvSun) * RAD2DEG
        val rSun = sqrt(xvSun * xvSun + yvSun * yvSun)
        val lonSun = rev(vSun + wSun) * DEG2RAD
        val xs = rSun * cos(lonSun)
        val ys = rSun * sin(lonSun)
        val zs = 0.0

        val results = ArrayList<CelestialBodyPosition>(9)
        results.add(eclipticToBody("Sun", "Mặt Trời (Sun)", "Hệ Mặt Trời", xs, ys, zs, cosObl, sinObl))

        // 2. Moon (geocentric + topocentric parallax correction)
        val nMoon = rev(125.1228 - 0.0529538083 * d) * DEG2RAD
        val iMoon = 5.1454 * DEG2RAD
        val wMoon = rev(318.0634 + 0.1643573223 * d) * DEG2RAD
        val aMoon = 60.2666 // Earth radii
        val eMoon = 0.054900
        val mMoon = rev(115.3654 + 13.0649929509 * d)
        val eaMoon = solveKepler(mMoon, eMoon)
        val xvM = aMoon * (cos(eaMoon) - eMoon)
        val yvM = aMoon * sqrt(1.0 - eMoon * eMoon) * sin(eaMoon)
        val vM = atan2(yvM, xvM)
        val rM = sqrt(xvM * xvM + yvM * yvM)

        var xhM = rM * (cos(nMoon) * cos(vM + wMoon) - sin(nMoon) * sin(vM + wMoon) * cos(iMoon))
        var yhM = rM * (sin(nMoon) * cos(vM + wMoon) + cos(nMoon) * sin(vM + wMoon) * cos(iMoon))
        var zhM = rM * (sin(vM + wMoon) * sin(iMoon))

        var lonM = atan2(yhM, xhM) * RAD2DEG
        var latM = atan2(zhM, sqrt(xhM * xhM + yhM * yhM)) * RAD2DEG

        // Leading lunar perturbations (Evection, Variation, Annual Equation)
        val ls = rev(mSun + wSun)
        val lm = rev((nMoon + wMoon) * RAD2DEG + mMoon)
        val dM = lm - ls
        val fM = lm - nMoon * RAD2DEG
        lonM += -1.274 * sin((mMoon - 2.0 * dM) * DEG2RAD) +
            0.658 * sin(2.0 * dM * DEG2RAD) -
            0.186 * sin(mSun * DEG2RAD) -
            0.059 * sin((2.0 * mMoon - 2.0 * dM) * DEG2RAD) -
            0.057 * sin((mMoon - 2.0 * dM + mSun) * DEG2RAD) +
            0.053 * sin((mMoon + 2.0 * dM) * DEG2RAD) +
            0.046 * sin((2.0 * dM - mSun) * DEG2RAD) +
            0.041 * sin((mMoon - mSun) * DEG2RAD) -
            0.035 * sin(dM * DEG2RAD) -
            0.031 * sin((mMoon + mSun) * DEG2RAD)
        latM += -0.173 * sin((fM - 2.0 * dM) * DEG2RAD) -
            0.055 * sin((mMoon - fM - 2.0 * dM) * DEG2RAD) -
            0.046 * sin((mMoon + fM - 2.0 * dM) * DEG2RAD) +
            0.033 * sin((fM + 2.0 * dM) * DEG2RAD)

        val lonMRad = lonM * DEG2RAD
        val latMRad = latM * DEG2RAD
        xhM = rM * cos(lonMRad) * cos(latMRad)
        yhM = rM * sin(lonMRad) * cos(latMRad)
        zhM = rM * sin(latMRad)

        // Geocentric equatorial (in Earth radii), then subtract observer vector for topocentric parallax
        val latRad = latDeg * DEG2RAD
        val xEqM = xhM - cos(latRad) * cos(lstRad)
        val yEqM = yhM * cosObl - zhM * sinObl - cos(latRad) * sin(lstRad)
        val zEqM = yhM * sinObl + zhM * cosObl - sin(latRad)
        val raMoon = rev(atan2(yEqM, xEqM) * RAD2DEG)
        val decMoon = atan2(zEqM, sqrt(xEqM * xEqM + yEqM * yEqM)) * RAD2DEG
        results.add(CelestialBodyPosition("Moon", "Mặt Trăng (Moon)", "Hệ Mặt Trời", raMoon, decMoon, rM * 6378.14 / 149597870.7))

        // 3. Planets
        data class PlanetElem(
            val id: String, val name: String,
            val n0: Double, val n1: Double,
            val i0: Double, val i1: Double,
            val w0: Double, val w1: Double,
            val a0: Double, val a1: Double,
            val e0: Double, val e1: Double,
            val m0: Double, val m1: Double
        )

        val planets = listOf(
            PlanetElem("Mercury", "Sao Thủy (Mercury)", 48.3313, 3.24587e-5, 7.0047, 5.00e-8, 29.1241, 1.01444e-5, 0.387098, 0.0, 0.205635, 5.59e-10, 168.6562, 4.0923344368),
            PlanetElem("Venus", "Sao Kim (Venus)", 76.6799, 2.46590e-5, 3.3946, 2.75e-8, 54.8910, 1.38374e-5, 0.723330, 0.0, 0.006773, -1.302e-9, 48.0052, 1.6021302244),
            PlanetElem("Mars", "Sao Hỏa (Mars)", 49.5574, 2.11081e-5, 1.8497, -1.78e-8, 286.5016, 2.92961e-5, 1.523688, 0.0, 0.093405, 2.516e-9, 18.6021, 0.5240207766),
            PlanetElem("Jupiter", "Sao Mộc (Jupiter)", 100.4542, 2.76854e-5, 1.3030, -1.557e-7, 273.8777, 1.64505e-5, 5.20256, 0.0, 0.048498, 4.469e-9, 19.8950, 0.0830853001),
            PlanetElem("Saturn", "Sao Thổ (Saturn)", 113.6634, 2.38980e-5, 2.4886, -1.081e-7, 339.3939, 2.97661e-5, 9.55475, 0.0, 0.055546, -9.499e-9, 316.9670, 0.0334442282),
            PlanetElem("Uranus", "Sao Thiên Vương (Uranus)", 74.0005, 1.3978e-5, 0.7733, 1.9e-8, 96.6612, 3.0565e-5, 19.18171, -1.55e-8, 0.047318, 7.45e-9, 142.5905, 0.011725806),
            PlanetElem("Neptune", "Sao Hải Vương (Neptune)", 131.7806, 3.0173e-5, 1.7700, -2.55e-7, 272.8461, -6.027e-6, 30.05826, 3.313e-8, 0.008606, 2.15e-9, 260.2471, 0.005995147)
        )

        for (p in planets) {
            val n = rev(p.n0 + p.n1 * d) * DEG2RAD
            val inc = (p.i0 + p.i1 * d) * DEG2RAD
            val w = rev(p.w0 + p.w1 * d) * DEG2RAD
            val a = p.a0 + p.a1 * d
            val e = p.e0 + p.e1 * d
            val m = rev(p.m0 + p.m1 * d)
            val ea = solveKepler(m, e)
            val xv = a * (cos(ea) - e)
            val yv = a * sqrt(1.0 - e * e) * sin(ea)
            val v = atan2(yv, xv)
            val r = sqrt(xv * xv + yv * yv)

            val xh = r * (cos(n) * cos(v + w) - sin(n) * sin(v + w) * cos(inc))
            val yh = r * (sin(n) * cos(v + w) + cos(n) * sin(v + w) * cos(inc))
            val zh = r * (sin(v + w) * sin(inc))

            // Geocentric ecliptic = heliocentric planet + geocentric Sun
            results.add(eclipticToBody(p.id, p.name, "Hệ Mặt Trời", xh + xs, yh + ys, zh + zs, cosObl, sinObl))
        }

        return results
    }

    private fun eclipticToBody(
        id: String,
        name: String,
        type: String,
        xg: Double,
        yg: Double,
        zg: Double,
        cosObl: Double,
        sinObl: Double
    ): CelestialBodyPosition {
        val xEq = xg
        val yEq = yg * cosObl - zg * sinObl
        val zEq = yg * sinObl + zg * cosObl
        val dist = sqrt(xEq * xEq + yEq * yEq + zEq * zEq)
        val ra = rev(atan2(yEq, xEq) * RAD2DEG)
        val dec = atan2(zEq, sqrt(xEq * xEq + yEq * yEq)) * RAD2DEG
        return CelestialBodyPosition(id, name, type, ra, dec, dist)
    }
}
